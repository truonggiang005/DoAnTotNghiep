package com.exam.service;

import com.exam.config.AppProperties;
import com.exam.model.*;
import com.exam.repository.*;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class TicketService {

    private static final String QR_PREFIX = "EX1";
    private static final Set<TicketStatus> INACTIVE_TICKET_STATUSES =
            EnumSet.of(TicketStatus.REVOKED, TicketStatus.EXPIRED);

    public record QrVerificationResult(
            boolean valid,
            String reasonCode,
            String message,
            ExamTicket ticket
    ) {
    }

    private final ExamTicketRepository examTicketRepository;
    private final ExamRoomSessionRepository examRoomSessionRepository;
    private final ExamRegistrationRepository examRegistrationRepository;
    private final ExamShiftRepository examShiftRepository;
    private final RoomRepository roomRepository;
    private final NotificationService notificationService;
    private final AuditLogService auditLogService;
    private final AppProperties appProperties;

    public TicketService(ExamTicketRepository examTicketRepository,
                         ExamRoomSessionRepository examRoomSessionRepository,
                         ExamRegistrationRepository examRegistrationRepository,
                         ExamShiftRepository examShiftRepository,
                         RoomRepository roomRepository,
                         NotificationService notificationService,
                         AuditLogService auditLogService,
                         AppProperties appProperties) {
        this.examTicketRepository = examTicketRepository;
        this.examRoomSessionRepository = examRoomSessionRepository;
        this.examRegistrationRepository = examRegistrationRepository;
        this.examShiftRepository = examShiftRepository;
        this.roomRepository = roomRepository;
        this.notificationService = notificationService;
        this.auditLogService = auditLogService;
        this.appProperties = appProperties;
    }

    @Transactional(readOnly = true)
    public List<ExamRoomSession> listRoomSessions(Long examId) {
        if (examId == null) {
            return examRoomSessionRepository.findAllByOrderByShiftExamDateDescShiftStartTimeAscRoomRoomCodeAsc();
        }
        return examRoomSessionRepository.findByShiftExamIdOrderByShiftExamDateAscShiftStartTimeAscRoomRoomCodeAsc(examId);
    }

    @Transactional(readOnly = true)
    public List<ExamTicket> listTickets(Long examId) {
        if (examId == null) {
            return examTicketRepository.findAll();
        }
        return examTicketRepository.findByRoomSessionShiftExamIdOrderByIssuedAtDesc(examId);
    }

    @Transactional(readOnly = true)
    public List<ExamTicket> listTicketsForStudent(Long studentId) {
        return examTicketRepository.findByStudentIdOrderByIssuedAtDesc(studentId);
    }

    @Transactional
    public ExamRoomSession ensureRoomSession(Long shiftId, Long roomId, User actor, HttpServletRequest request) {
        ExamShift shift = examShiftRepository.findById(shiftId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy ca thi #" + shiftId));
        Room room = roomRepository.findById(roomId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy phòng thi #" + roomId));
        if (!room.isActive()) {
            throw new IllegalArgumentException("Phòng " + room.getRoomCode() + " đang tạm ngưng.");
        }

        return examRoomSessionRepository.findByShiftIdAndRoomId(shiftId, roomId)
                .orElseGet(() -> {
                    ExamRoomSession session = new ExamRoomSession();
                    session.setShift(shift);
                    session.setRoom(room);
                    session.setStationStatus(StationStatus.NOT_STARTED);
                    ExamRoomSession saved = examRoomSessionRepository.save(session);
                    auditLogService.record(actor, actor.getUsername(), "CREATE_ROOM_SESSION",
                            "ROOM_SESSION", String.valueOf(saved.getId()),
                            "Mở phiên phòng " + room.getRoomCode() + " cho ca " + shift.getShiftCode(), request);
                    return saved;
                });
    }

    @Transactional
    public ExamTicket issueTicket(Long registrationId, Long roomSessionId, String seatNumber,
                                  User actor, HttpServletRequest request) {
        ExamRegistration reg = examRegistrationRepository.findById(registrationId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy đăng ký thi #" + registrationId));
        if (reg.getStatus() == RegistrationStatus.CANCELLED) {
            throw new IllegalArgumentException("Đăng ký thi đã bị hủy.");
        }

        ExamRoomSession session = examRoomSessionRepository.findById(roomSessionId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy phiên phòng-ca #" + roomSessionId));

        if (!reg.getExam().getId().equals(session.getShift().getExam().getId())
                || !reg.getSubject().getId().equals(session.getShift().getSubject().getId())) {
            throw new IllegalArgumentException("Đăng ký môn " + reg.getSubject().getSubjectCode()
                    + " không khớp với ca thi môn " + session.getShift().getSubject().getSubjectCode());
        }

        if (examTicketRepository.existsActiveTicketForRegistration(reg.getId(), INACTIVE_TICKET_STATUSES)) {
            throw new IllegalArgumentException("Đăng ký này đã có vé QR hiệu lực. Nếu đổi phòng/ca hãy dùng chức năng Đổi phòng/ca.");
        }

        ExamTicket ticket = createSignedTicket(reg, session, seatNumber);
        reg.setStatus(RegistrationStatus.SCHEDULED);
        examRegistrationRepository.save(reg);

        notificationService.notifyUser(
                reg.getStudent().getUser(),
                "Đã cấp vé dự thi QR - Môn " + reg.getSubject().getSubjectCode(),
                "Bạn được xếp vào phòng " + session.getRoom().getRoomCode()
                        + ", ghế " + ticket.getSeatNumber()
                        + ", ca " + session.getShift().getShiftCode()
                        + " ngày " + session.getShift().getExamDate()
                        + " (" + session.getShift().getStartTime() + "-" + session.getShift().getEndTime() + ")."
        );

        auditLogService.record(actor, actor.getUsername(), "ISSUE_EXAM_TICKET",
                "EXAM_TICKET", String.valueOf(ticket.getId()),
                "Cấp vé QR cho SV " + reg.getStudent().getStudentCode()
                        + " phòng " + session.getRoom().getRoomCode()
                        + " ca " + session.getShift().getShiftCode(), request);
        return ticket;
    }

    @Transactional
    public ExamTicket reassignTicket(Long oldTicketId, Long newRoomSessionId, String newSeatNumber,
                                     String reason, User actor, HttpServletRequest request) {
        ExamTicket oldTicket = examTicketRepository.findById(oldTicketId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy vé #" + oldTicketId));
        if (oldTicket.getStatus().isTerminalLocked()) {
            throw new IllegalArgumentException("Vé đã kết thúc (" + oldTicket.getStatus().getDisplayName()
                    + "), không thể đổi phòng/ca.");
        }
        if (oldTicket.getRoomSession().getId().equals(newRoomSessionId)) {
            throw new IllegalArgumentException("Phòng/ca mới phải khác phòng/ca hiện tại.");
        }

        ExamRoomSession newSession = examRoomSessionRepository.findById(newRoomSessionId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy phiên phòng-ca #" + newRoomSessionId));
        ExamRegistration reg = oldTicket.getRegistration();
        if (!reg.getExam().getId().equals(newSession.getShift().getExam().getId())
                || !reg.getSubject().getId().equals(newSession.getShift().getSubject().getId())) {
            throw new IllegalArgumentException("Ca thi mới không khớp kỳ thi hoặc môn thi của sinh viên.");
        }

        String revokeNote = (reason == null || reason.isBlank())
                ? "Đổi sang phòng " + newSession.getRoom().getRoomCode() + " / ca " + newSession.getShift().getShiftCode()
                : reason.trim();

        // Hủy mã cũ trước khi cấp mã mới để bảo đảm mỗi SV mỗi ca tối đa 1 vé hiệu lực
        oldTicket.setStatus(TicketStatus.REVOKED);
        oldTicket.setRevokedAt(Instant.now());
        oldTicket.setRevokedReason(revokeNote);
        oldTicket.setActiveSessionToken(null);
        oldTicket.setActiveDeviceFingerprint(null);
        oldTicket.setSessionExpiresAt(null);
        examTicketRepository.saveAndFlush(oldTicket);

        ExamTicket newTicket = createSignedTicket(reg, newSession, newSeatNumber);

        notificationService.notifyUser(
                reg.getStudent().getUser(),
                "Thay đổi phòng/ca thi & cấp lại vé QR",
                "Vé cũ tại phòng " + oldTicket.getRoomSession().getRoom().getRoomCode()
                        + " đã bị hủy (" + revokeNote + "). Vé mới của bạn: phòng "
                        + newSession.getRoom().getRoomCode() + ", ghế " + newTicket.getSeatNumber()
                        + ", ca " + newSession.getShift().getShiftCode()
                        + " ngày " + newSession.getShift().getExamDate() + "."
        );

        auditLogService.record(actor, actor.getUsername(), "REASSIGN_EXAM_TICKET",
                "EXAM_TICKET", String.valueOf(newTicket.getId()),
                "Hủy vé cũ #" + oldTicket.getId() + ", cấp vé mới #" + newTicket.getId()
                        + " (" + newSession.getRoom().getRoomCode() + " / " + newSession.getShift().getShiftCode() + ")",
                request);
        return newTicket;
    }

    @Transactional
    public void revokeTicket(Long ticketId, String reason, User actor, HttpServletRequest request) {
        ExamTicket ticket = examTicketRepository.findById(ticketId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy vé #" + ticketId));
        if (ticket.getStatus().isTerminalLocked()) {
            throw new IllegalArgumentException("Vé đã ở trạng thái kết thúc: " + ticket.getStatus().getDisplayName());
        }
        String note = (reason == null || reason.isBlank()) ? "Thu hồi bởi cán bộ khảo thí" : reason.trim();
        ticket.setStatus(TicketStatus.REVOKED);
        ticket.setRevokedAt(Instant.now());
        ticket.setRevokedReason(note);
        ticket.setActiveSessionToken(null);
        ticket.setActiveDeviceFingerprint(null);
        ticket.setSessionExpiresAt(null);
        examTicketRepository.save(ticket);

        auditLogService.record(actor, actor.getUsername(), "REVOKE_EXAM_TICKET",
                "EXAM_TICKET", String.valueOf(ticketId),
                "Thu hồi vé SV " + ticket.getStudent().getStudentCode() + ": " + note, request);
    }

    @Transactional(readOnly = true)
    public QrVerificationResult verifyQrPayload(String rawPayload) {
        ZoneId zone = ZoneId.of(appProperties.getTicket().getZoneId());
        return verifyQrPayload(rawPayload, LocalDateTime.now(zone));
    }

    @Transactional(readOnly = true)
    public QrVerificationResult verifyQrPayload(String rawPayload, LocalDateTime currentTime) {
        if (rawPayload == null || rawPayload.isBlank()) {
            return new QrVerificationResult(false, "EMPTY_QR", "Mã QR trống.", null);
        }
        String[] parts = rawPayload.trim().split("\\|");
        if (parts.length != 3 || !QR_PREFIX.equals(parts[0])) {
            return new QrVerificationResult(false, "INVALID_FORMAT", "Định dạng mã QR không hợp lệ.", null);
        }

        String ticketUuid = parts[1];
        String providedSig = parts[2];
        ExamTicket ticket = examTicketRepository.findByTicketUuid(ticketUuid).orElse(null);
        if (ticket == null) {
            return new QrVerificationResult(false, "NOT_FOUND", "Không tìm thấy vé trên hệ thống.", null);
        }

        String expectedSig = computeSignature(
                ticket.getTicketUuid(),
                ticket.getStudent().getId(),
                ticket.getRoomSession().getId(),
                ticket.getIssuedAt(),
                ticket.getKeyVersion()
        );
        if (!constantTimeEquals(expectedSig, providedSig) || !constantTimeEquals(expectedSig, ticket.getSignature())) {
            return new QrVerificationResult(false, "INVALID_SIGNATURE", "Chữ ký số vé QR không hợp lệ (nghi ngờ giả mạo).", ticket);
        }

        if (ticket.getStatus() == TicketStatus.REVOKED) {
            return new QrVerificationResult(false, "TICKET_REVOKED", "Vé đã bị hủy do đổi phòng/ca hoặc thu hồi.", ticket);
        }
        if (ticket.getStatus() == TicketStatus.EXPIRED) {
            return new QrVerificationResult(false, "TICKET_EXPIRED", "Vé đã hết hạn.", ticket);
        }
        if (ticket.getStatus() == TicketStatus.VERIFIED_GREEN || ticket.getStatus() == TicketStatus.MANUAL_APPROVED) {
            return new QrVerificationResult(false, "ALREADY_CHECKED_IN", "Vé đã điểm danh vào phòng một lần và đã khóa.", ticket);
        }
        if (ticket.getStatus() == TicketStatus.MANUAL_REJECTED) {
            return new QrVerificationResult(false, "TICKET_REJECTED", "Vé đã bị từ chối vào phòng.", ticket);
        }

        ExamShift shift = ticket.getRoomSession().getShift();
        LocalDateTime validFrom = LocalDateTime.of(shift.getExamDate(), shift.getStartTime())
                .minusMinutes(shift.getCheckinOpenMinutesBefore());
        LocalDateTime validUntil = LocalDateTime.of(shift.getExamDate(), shift.getEndTime());

        if (!currentTime.toLocalDate().equals(shift.getExamDate())
                || currentTime.isBefore(validFrom)
                || currentTime.isAfter(validUntil)) {
            return new QrVerificationResult(false, "OUTSIDE_SHIFT_WINDOW",
                    "Vé chỉ hiệu lực trong ngày " + shift.getExamDate()
                            + " từ " + validFrom.toLocalTime() + " đến " + validUntil.toLocalTime() + ".",
                    ticket);
        }

        return new QrVerificationResult(true, "QR_VALID", "Vé QR hợp lệ.", ticket);
    }

    public String buildQrPayload(ExamTicket ticket) {
        return QR_PREFIX + "|" + ticket.getTicketUuid() + "|" + ticket.getSignature();
    }

    public byte[] renderQrPng(ExamTicket ticket, int size) {
        String payload = buildQrPayload(ticket);
        try {
            QRCodeWriter writer = new QRCodeWriter();
            BitMatrix matrix = writer.encode(
                    payload,
                    BarcodeFormat.QR_CODE,
                    size,
                    size,
                    Map.of(EncodeHintType.MARGIN, 1)
            );
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            MatrixToImageWriter.writeToStream(matrix, "PNG", out);
            return out.toByteArray();
        } catch (WriterException | IOException ex) {
            throw new IllegalStateException("Không tạo được ảnh QR.", ex);
        }
    }

    @Transactional(readOnly = true)
    public ExamTicket getTicketForStudentOrThrow(Long ticketId, Student student) {
        ExamTicket ticket = examTicketRepository.findById(ticketId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy vé #" + ticketId));
        if (!ticket.getStudent().getId().equals(student.getId())) {
            throw new SecurityException("Bạn không có quyền xem vé của sinh viên khác.");
        }
        return ticket;
    }

    private ExamTicket createSignedTicket(ExamRegistration reg, ExamRoomSession session, String rawSeatNumber) {
        Student student = reg.getStudent();
        ExamShift shift = session.getShift();

        if (!session.getRoom().isActive()) {
            throw new IllegalArgumentException("Phòng " + session.getRoom().getRoomCode() + " đang tạm ngưng.");
        }
        if (examTicketRepository.existsActiveTicketForStudentAndShift(student.getId(), shift.getId(), INACTIVE_TICKET_STATUSES)) {
            throw new IllegalArgumentException("Sinh viên " + student.getStudentCode()
                    + " đã có vé hiệu lực trong ca " + shift.getShiftCode() + ".");
        }

        long currentCount = examTicketRepository.countByRoomSessionIdAndStatusNot(session.getId(), TicketStatus.REVOKED);
        if (currentCount >= session.getRoom().getCapacity()) {
            throw new IllegalArgumentException("Phòng " + session.getRoom().getRoomCode() + " đã đủ sức chứa ("
                    + session.getRoom().getCapacity() + ").");
        }

        String seat = (rawSeatNumber == null || rawSeatNumber.isBlank())
                ? String.format("S%02d", currentCount + 1)
                : rawSeatNumber.trim().toUpperCase();

        String uuid = UUID.randomUUID().toString();
        Instant issuedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String keyVersion = appProperties.getTicket().getKeyVersion();
        String signature = computeSignature(uuid, student.getId(), session.getId(), issuedAt, keyVersion);

        ExamTicket ticket = new ExamTicket();
        ticket.setRegistration(reg);
        ticket.setStudent(student);
        ticket.setRoomSession(session);
        ticket.setSeatNumber(seat);
        ticket.setTicketUuid(uuid);
        ticket.setKeyVersion(keyVersion);
        ticket.setIssuedAt(issuedAt);
        ticket.setSignature(signature);
        ticket.setStatus(TicketStatus.ISSUED);
        ticket.setRetryCount(0);
        return examTicketRepository.save(ticket);
    }

    private String computeSignature(String ticketUuid, Long studentId, Long roomSessionId,
                                    Instant issuedAt, String keyVersion) {
        String message = ticketUuid + "|" + studentId + "|" + roomSessionId + "|"
                + issuedAt.toEpochMilli() + "|" + keyVersion;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            byte[] keyBytes = appProperties.getTicket().getHmacSecret().getBytes(StandardCharsets.UTF_8);
            mac.init(new SecretKeySpec(keyBytes, "HmacSHA256"));
            byte[] digest = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Lỗi ký số vé QR", ex);
        }
    }

    private boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8)
        );
    }
}
