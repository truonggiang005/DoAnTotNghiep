package com.exam.service;

import com.exam.config.AppProperties;
import com.exam.model.*;
import com.exam.repository.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

@Service
public class ScanStationService {

    public record QrScanResponse(
            boolean ok,
            String reasonCode,
            String message,
            String sessionToken,
            int expiresInSeconds,
            Long ticketId,
            String studentCode,
            String fullName,
            String seatNumber,
            int retryCount,
            boolean requiresManualReview,
            String idCardNumber
    ) {
        public static QrScanResponse rejected(String reasonCode, String message, boolean manualReview, ExamTicket t) {
            return new QrScanResponse(
                    false, reasonCode, message, null, 0,
                    t == null ? null : t.getId(),
                    t == null ? null : t.getStudent().getStudentCode(),
                    t == null ? null : t.getStudent().getUser().getFullName(),
                    t == null ? null : t.getSeatNumber(),
                    t == null ? 0 : t.getRetryCount(),
                    manualReview,
                    t == null ? null : t.getStudent().getIdCardNumber()
            );
        }
    }

    public record FaceVerifyResponse(
            boolean ok,
            boolean rejectedNoSession,
            String decision,
            String reasonCode,
            String message,
            String nextSessionToken,
            Long ticketId,
            String studentCode,
            String fullName,
            String seatNumber,
            String idCardNumber,
            Double similarity,
            Double livenessScore,
            Double qualityScore,
            int latencyMs,
            boolean ticketLocked
    ) {
    }

    private final ProctorRepository proctorRepository;
    private final ProctorAssignmentRepository proctorAssignmentRepository;
    private final ExamRoomSessionRepository examRoomSessionRepository;
    private final ExamTicketRepository examTicketRepository;
    private final VerificationAttemptRepository verificationAttemptRepository;
    private final IncidentRepository incidentRepository;
    private final TicketService ticketService;
    private final FaceProfileService faceProfileService;
    private final FaceMatchingService faceMatchingService;
    private final NotificationService notificationService;
    private final AuditLogService auditLogService;
    private final AppProperties appProperties;

    public ScanStationService(ProctorRepository proctorRepository,
                              ProctorAssignmentRepository proctorAssignmentRepository,
                              ExamRoomSessionRepository examRoomSessionRepository,
                              ExamTicketRepository examTicketRepository,
                              VerificationAttemptRepository verificationAttemptRepository,
                              IncidentRepository incidentRepository,
                              TicketService ticketService,
                              FaceProfileService faceProfileService,
                              FaceMatchingService faceMatchingService,
                              NotificationService notificationService,
                              AuditLogService auditLogService,
                              AppProperties appProperties) {
        this.proctorRepository = proctorRepository;
        this.proctorAssignmentRepository = proctorAssignmentRepository;
        this.examRoomSessionRepository = examRoomSessionRepository;
        this.examTicketRepository = examTicketRepository;
        this.verificationAttemptRepository = verificationAttemptRepository;
        this.incidentRepository = incidentRepository;
        this.ticketService = ticketService;
        this.faceProfileService = faceProfileService;
        this.faceMatchingService = faceMatchingService;
        this.notificationService = notificationService;
        this.auditLogService = auditLogService;
        this.appProperties = appProperties;
    }

    @Transactional(readOnly = true)
    public Proctor getProctorByUsernameOrThrow(String username) {
        return proctorRepository.findByUserUsernameIgnoreCase(username)
                .orElseThrow(() -> new IllegalStateException("Tài khoản chưa gắn hồ sơ giám thị: " + username));
    }

    @Transactional(readOnly = true)
    public List<ProctorAssignment> listProctorAssignments(Long proctorId) {
        return proctorAssignmentRepository
                .findByProctorIdOrderByRoomSessionShiftExamDateDescRoomSessionShiftStartTimeAsc(proctorId);
    }

    @Transactional(readOnly = true)
    public List<ProctorAssignment> listAssignmentsForExam(Long examId) {
        if (examId == null) {
            return List.of();
        }
        return proctorAssignmentRepository
                .findByRoomSessionShiftExamIdOrderByRoomSessionShiftExamDateAscRoomSessionRoomRoomCodeAsc(examId);
    }

    @Transactional
    public ProctorAssignment assignProctorManually(Long roomSessionId, Long proctorId,
                                                   ProctorRoleInRoom role, User staff, HttpServletRequest request) {
        ExamRoomSession session = examRoomSessionRepository.findById(roomSessionId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy phòng-ca #" + roomSessionId));
        Proctor proctor = proctorRepository.findById(proctorId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy giám thị #" + proctorId));
        if (!proctor.isActive()) {
            throw new IllegalArgumentException("Giám thị " + proctor.getProctorCode() + " đang tạm nghỉ.");
        }
        if (proctorAssignmentRepository.findByRoomSessionIdAndProctorId(roomSessionId, proctorId).isPresent()) {
            throw new IllegalArgumentException("Giám thị " + proctor.getProctorCode() + " đã được phân công phòng này.");
        }

        ProctorAssignment assignment = new ProctorAssignment();
        assignment.setRoomSession(session);
        assignment.setProctor(proctor);
        assignment.setRoleInRoom(role == null ? ProctorRoleInRoom.CHIEF : role);
        assignment.setAssignmentSource(AssignmentSource.MANUAL);
        assignment.setCheckinStatus(ProctorCheckinStatus.ASSIGNED);
        ProctorAssignment saved = proctorAssignmentRepository.save(assignment);

        auditLogService.record(staff, staff.getUsername(), "ASSIGN_PROCTOR_MANUAL",
                "PROCTOR_ASSIGNMENT", String.valueOf(saved.getId()),
                "Phân công " + proctor.getProctorCode() + " phòng " + session.getRoom().getRoomCode()
                        + " ca " + session.getShift().getShiftCode(), request);
        return saved;
    }

    @Transactional
    public void proctorCheckIn(Long roomSessionId, Proctor proctor, HttpServletRequest request) {
        ProctorAssignment assignment = proctorAssignmentRepository
                .findByRoomSessionIdAndProctorId(roomSessionId, proctor.getId())
                .orElseThrow(() -> new IllegalArgumentException("Bạn không được phân công vào phòng thi này."));
        if (assignment.getCheckinStatus() == ProctorCheckinStatus.REPLACED
                || assignment.getCheckinStatus() == ProctorCheckinStatus.ABSENT) {
            throw new IllegalArgumentException("Phân công này không còn hiệu lực để check-in.");
        }
        assignment.setCheckinStatus(ProctorCheckinStatus.CHECKED_IN);
        assignment.setCheckedInAt(Instant.now());
        proctorAssignmentRepository.save(assignment);

        auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(), "PROCTOR_CHECKIN",
                "ROOM_SESSION", String.valueOf(roomSessionId),
                "Giám thị " + proctor.getProctorCode() + " check-in phòng "
                        + assignment.getRoomSession().getRoom().getRoomCode(), request);
    }

    @Transactional
    public void updateStationStatus(Long roomSessionId, Proctor proctor, StationStatus newStatus, HttpServletRequest request) {
        ProctorAssignment assignment = requireCheckedInAssignment(roomSessionId, proctor);
        ExamRoomSession session = assignment.getRoomSession();
        session.setStationStatus(newStatus);
        if (newStatus == StationStatus.OPEN) {
            if (session.getOpenedAt() == null) {
                session.setOpenedAt(Instant.now());
            }
            session.setOpenedBy(proctor.getUser());
        } else if (newStatus == StationStatus.CLOSED) {
            session.setClosedAt(Instant.now());
        }
        examRoomSessionRepository.save(session);

        auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(), "STATION_" + newStatus.name(),
                "ROOM_SESSION", String.valueOf(roomSessionId),
                "Chuyển trạng thái trạm phòng " + session.getRoom().getRoomCode() + " -> " + newStatus, request);
    }

    @Transactional(readOnly = true)
    public ExamRoomSession getAuthorizedStationSession(Long roomSessionId, Proctor proctor) {
        return requireCheckedInAssignment(roomSessionId, proctor).getRoomSession();
    }

    @Transactional(readOnly = true)
    public List<ExamTicket> listRoomTickets(Long roomSessionId) {
        return examTicketRepository.findByRoomSessionIdOrderBySeatNumberAscIdAsc(roomSessionId)
                .stream()
                .filter(t -> t.getStatus() != TicketStatus.REVOKED)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<Incident> listRoomIncidents(Long roomSessionId) {
        return incidentRepository.findByRoomSessionIdOrderByCreatedAtDesc(roomSessionId);
    }

    @Transactional
    public QrScanResponse openScanSessionFromQr(Long roomSessionId, Proctor proctor,
                                                String qrPayload, String deviceFingerprint,
                                                HttpServletRequest request) {
        ZoneId zone = ZoneId.of(appProperties.getTicket().getZoneId());
        return openScanSessionFromQr(roomSessionId, proctor, qrPayload, deviceFingerprint, LocalDateTime.now(zone), request);
    }

    @Transactional
    public QrScanResponse openScanSessionFromQr(Long roomSessionId, Proctor proctor,
                                                String qrPayload, String deviceFingerprint,
                                                LocalDateTime currentTime, HttpServletRequest request) {
        ExamRoomSession stationSession = requireOpenStation(roomSessionId, proctor);
        String device = (deviceFingerprint == null || deviceFingerprint.isBlank()) ? "UNKNOWN_DEVICE" : deviceFingerprint.trim();

        TicketService.QrVerificationResult qrRes = ticketService.verifyQrPayload(qrPayload, currentTime);
        if (!qrRes.valid()) {
            return QrScanResponse.rejected(qrRes.reasonCode(), qrRes.message(), false, qrRes.ticket());
        }

        ExamTicket lockedTicket = examTicketRepository.findByIdForUpdate(qrRes.ticket().getId())
                .orElseThrow(() -> new IllegalStateException("Không tìm thấy vé."));

        if (!lockedTicket.getRoomSession().getId().equals(stationSession.getId())) {
            return QrScanResponse.rejected(
                    "WRONG_ROOM",
                    "Vé thuộc phòng " + lockedTicket.getRoomSession().getRoom().getRoomCode()
                            + " (ca " + lockedTicket.getRoomSession().getShift().getShiftCode() + "), không phải phòng này.",
                    false, lockedTicket);
        }

        if (lockedTicket.getStatus() == TicketStatus.FLAGGED_RED) {
            return QrScanResponse.rejected(
                    "TICKET_FLAGGED_RED",
                    "Vé đang ở trạng thái Đỏ. Giám thị cần đối chiếu giấy tờ và xử lý thủ công.",
                    true, lockedTicket);
        }

        Instant now = Instant.now();
        if (lockedTicket.getActiveSessionToken() != null
                && lockedTicket.getSessionExpiresAt() != null
                && lockedTicket.getSessionExpiresAt().isAfter(now)
                && !device.equals(lockedTicket.getActiveDeviceFingerprint())) {
            auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                    "CONCURRENT_TICKET_DETECTED", "EXAM_TICKET", String.valueOf(lockedTicket.getId()),
                    "Phát hiện hai thiết bị dùng cùng một vé " + lockedTicket.getStudent().getStudentCode(), request);
            return QrScanResponse.rejected(
                    "CONCURRENT_DEVICE_CONFLICT",
                    "Vé này đang được xác thực trên một thiết bị khác. Không thể mở cùng lúc trên hai máy.",
                    false, lockedTicket);
        }

        Student student = lockedTicket.getStudent();
        if (student.isNoFaceBypassAllowed()) {
            lockedTicket.setStatus(TicketStatus.FLAGGED_RED);
            clearActiveSession(lockedTicket);
            examTicketRepository.save(lockedTicket);
            return QrScanResponse.rejected(
                    "NO_FACE_BYPASS_REQUIRED",
                    "Thí sinh thuộc diện lối không dùng mặt. Giám thị đối chiếu giấy tờ và xác nhận thủ công.",
                    true, lockedTicket);
        }

        FaceProfile approvedProfile = faceProfileService.getActiveApprovedProfile(student.getId()).orElse(null);
        if (approvedProfile == null || approvedProfile.getEmbeddingEncrypted() == null) {
            return QrScanResponse.rejected(
                    "NO_APPROVED_FACE_PROFILE",
                    "Sinh viên chưa có ảnh thẻ được duyệt kèm đặc trưng khuôn mặt. Giám thị kiểm tra lại hồ sơ.",
                    false, lockedTicket);
        }

        int ttl = appProperties.getTicket().getScanSessionSeconds();
        String sessionToken = UUID.randomUUID().toString();
        lockedTicket.setStatus(TicketStatus.IN_VERIFICATION);
        lockedTicket.setActiveSessionToken(sessionToken);
        lockedTicket.setActiveDeviceFingerprint(device);
        lockedTicket.setSessionExpiresAt(now.plusSeconds(ttl));
        examTicketRepository.save(lockedTicket);

        return new QrScanResponse(
                true,
                "SESSION_OPENED",
                "Vé hợp lệ. Mời sinh viên nhìn thẳng vào camera để xác thực khuôn mặt trong " + ttl + " giây.",
                sessionToken,
                ttl,
                lockedTicket.getId(),
                student.getStudentCode(),
                student.getUser().getFullName(),
                lockedTicket.getSeatNumber(),
                lockedTicket.getRetryCount(),
                false,
                student.getIdCardNumber()
        );
    }

    @Transactional
    public FaceVerifyResponse verifyFaceInSession(Long roomSessionId, Proctor proctor,
                                                    String sessionToken, String deviceFingerprint,
                                                    byte[] liveImageBytes, String filename,
                                                    HttpServletRequest request) {
        requireOpenStation(roomSessionId, proctor);
        String device = (deviceFingerprint == null || deviceFingerprint.isBlank()) ? "UNKNOWN_DEVICE" : deviceFingerprint.trim();

        if (sessionToken == null || sessionToken.isBlank()) {
            auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                    "FACE_REJECTED_NO_SESSION", "ROOM_SESSION", String.valueOf(roomSessionId),
                    "Từ chối ảnh vì không có sessionToken quét QR hợp lệ", request);
            return new FaceVerifyResponse(false, true, "ERROR", "NO_ACTIVE_SCAN_SESSION",
                    "Không có phiên quét mặt hợp lệ. Phải quét vé QR trước khi gửi ảnh.",
                    null, null, null, null, null, null, null, null, null, 0, false);
        }

        ExamTicket ticket = examTicketRepository.findByActiveSessionTokenForUpdate(sessionToken.trim()).orElse(null);
        if (ticket == null) {
            return new FaceVerifyResponse(false, true, "ERROR", "NO_ACTIVE_SCAN_SESSION",
                    "Phiên quét mặt không tồn tại hoặc đã đóng. Vui lòng quét lại vé QR.",
                    null, null, null, null, null, null, null, null, null, 0, false);
        }
        if (!ticket.getRoomSession().getId().equals(roomSessionId)
                || !device.equals(ticket.getActiveDeviceFingerprint())) {
            return new FaceVerifyResponse(false, true, "ERROR", "DEVICE_OR_ROOM_MISMATCH",
                    "Phiên quét không khớp thiết bị hoặc phòng thi hiện tại.",
                    null, ticket.getId(), null, null, null, null, null, null, null, 0, false);
        }

        AttemptType attemptType = ticket.getRetryCount() > 0 ? AttemptType.RETRY_CHECKIN : AttemptType.ENTRY_CHECKIN;
        Instant now = Instant.now();
        if (ticket.getSessionExpiresAt() == null || !ticket.getSessionExpiresAt().isAfter(now)) {
            restoreBeforeVerification(ticket);
            clearActiveSession(ticket);
            examTicketRepository.save(ticket);
            saveAttempt(ticket, attemptType, sessionToken, proctor.getUser(),
                    null, null, null, "ERROR", "SESSION_EXPIRED", 0);
            return new FaceVerifyResponse(false, true, "ERROR", "SESSION_EXPIRED",
                    "Phiên quét mặt ngắn đã hết hạn. Vé chưa bị khóa, vui lòng quét lại QR.",
                    null, ticket.getId(), ticket.getStudent().getStudentCode(),
                    ticket.getStudent().getUser().getFullName(), ticket.getSeatNumber(),
                    null, null, null, null, 0, false);
        }

        FaceMatchingService.MatchOutcome outcome = faceMatchingService.verifyStudentFace(
                ticket.getStudent(), liveImageBytes, filename, ticket.getRetryCount());

        String nextToken = null;
        boolean ticketLocked = false;
        switch (outcome.decision()) {
            case GREEN -> {
                ticket.setStatus(TicketStatus.VERIFIED_GREEN);
                ticket.setCheckedInAt(now);
                ticket.setVerifiedMethod(VerifiedMethod.FACE_AUTO);
                clearActiveSession(ticket);
                ticketLocked = true;
                auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                        "STATION_CHECKIN_GREEN", "EXAM_TICKET", String.valueOf(ticket.getId()),
                        "SV " + ticket.getStudent().getStudentCode() + " điểm danh Xanh (sim=" + outcome.similarity() + ")",
                        request);
            }
            case YELLOW -> {
                ticket.setStatus(TicketStatus.RETRY_YELLOW);
                ticket.setRetryCount(1);
                nextToken = UUID.randomUUID().toString();
                ticket.setActiveSessionToken(nextToken);
                ticket.setSessionExpiresAt(now.plusSeconds(appProperties.getTicket().getScanSessionSeconds()));
                auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                        "STATION_CHECKIN_YELLOW", "EXAM_TICKET", String.valueOf(ticket.getId()),
                        "SV " + ticket.getStudent().getStudentCode() + " vùng Vàng, cho phép thử lại 1 lần",
                        request);
            }
            case RED -> {
                ticket.setStatus(TicketStatus.FLAGGED_RED);
                clearActiveSession(ticket);
                if ("SPOOF_SUSPECTED".equals(outcome.reasonCode())) {
                    recordIncident(ticket.getRoomSession(), ticket, IncidentType.SPOOF_ATTEMPT,
                            IncidentSeverity.HIGH,
                            "Nghi ngờ giả mạo khuôn mặt khi điểm danh SV " + ticket.getStudent().getStudentCode(),
                            "Chuyển sang ca Đỏ chờ giám thị đối chiếu giấy tờ", proctor.getUser());
                    notificationService.notifyStaff(
                            "Cảnh báo giả mạo khuôn mặt - Phòng " + ticket.getRoomSession().getRoom().getRoomCode(),
                            "Phát hiện nghi ngờ giả mạo (liveness thấp) đối với SV "
                                    + ticket.getStudent().getStudentCode() + " tại phòng "
                                    + ticket.getRoomSession().getRoom().getRoomCode() + "."
                    );
                }
                auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                        "STATION_CHECKIN_RED", "EXAM_TICKET", String.valueOf(ticket.getId()),
                        "SV " + ticket.getStudent().getStudentCode() + " bị gắn Đỏ (" + outcome.reasonCode() + ")",
                        request);
            }
            case ERROR -> {
                // Quét mặt lỗi thì chưa khóa vé và không tính mất lượt thử
                restoreBeforeVerification(ticket);
                clearActiveSession(ticket);
            }
        }

        examTicketRepository.save(ticket);
        saveAttempt(ticket, attemptType, sessionToken, proctor.getUser(),
                outcome.similarity(), outcome.livenessScore(), outcome.qualityScore(),
                outcome.decision().name(), outcome.reasonCode(), outcome.latencyMs());

        Student st = ticket.getStudent();
        return new FaceVerifyResponse(
                outcome.decision() == FaceMatchingService.MatchDecision.GREEN,
                false,
                outcome.decision().name(),
                outcome.reasonCode(),
                outcome.message(),
                nextToken,
                ticket.getId(),
                st.getStudentCode(),
                st.getUser().getFullName(),
                ticket.getSeatNumber(),
                st.getIdCardNumber(),
                outcome.similarity(),
                outcome.livenessScore(),
                outcome.qualityScore(),
                outcome.latencyMs(),
                ticketLocked
        );
    }

    @Transactional
    public void resolveRedOrBypassCase(Long roomSessionId, Proctor proctor, Long ticketId,
                                       String action, VerifiedMethod method, String reason,
                                       HttpServletRequest request) {
        requireCheckedInAssignment(roomSessionId, proctor);
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Giám thị bắt buộc ghi rõ lý do đối chiếu giấy tờ.");
        }

        ExamTicket ticket = examTicketRepository.findByIdForUpdate(ticketId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy vé #" + ticketId));
        if (!ticket.getRoomSession().getId().equals(roomSessionId)) {
            throw new IllegalArgumentException("Vé không thuộc phòng thi này.");
        }
        if (ticket.getStatus().isTerminalLocked()) {
            throw new IllegalArgumentException("Vé đã được chốt trạng thái (" + ticket.getStatus().getDisplayName() + ").");
        }

        VerifiedMethod effectiveMethod = method == null ? VerifiedMethod.MANUAL_OVERRIDE : method;
        if (effectiveMethod == VerifiedMethod.NO_FACE_BYPASS) {
            if (!ticket.getStudent().isNoFaceBypassAllowed()) {
                throw new IllegalArgumentException("Sinh viên này chưa được Cán bộ khảo thí bật quyền lối không dùng mặt.");
            }
        } else if (ticket.getStatus() != TicketStatus.FLAGGED_RED) {
            throw new IllegalArgumentException("Chỉ vé trạng thái Đỏ mới xử lý xác nhận thủ công.");
        }

        String trimmedReason = reason.trim();
        clearActiveSession(ticket);
        ticket.setOverrideBy(proctor.getUser());
        ticket.setOverrideReason(trimmedReason);

        if ("APPROVE".equalsIgnoreCase(action)) {
            ticket.setStatus(TicketStatus.MANUAL_APPROVED);
            ticket.setCheckedInAt(Instant.now());
            ticket.setVerifiedMethod(effectiveMethod);
            examTicketRepository.save(ticket);

            IncidentType incType = effectiveMethod == VerifiedMethod.NO_FACE_BYPASS
                    ? IncidentType.NO_FACE_BYPASS_USED
                    : IncidentType.ID_MISMATCH;
            IncidentSeverity sev = effectiveMethod == VerifiedMethod.NO_FACE_BYPASS
                    ? IncidentSeverity.LOW
                    : IncidentSeverity.MEDIUM;
            recordIncident(ticket.getRoomSession(), ticket, incType, sev,
                    "Xử lý ngoại lệ cho SV " + ticket.getStudent().getStudentCode() + ": " + trimmedReason,
                    "Giám thị đối chiếu giấy tờ và cho phép vào phòng", proctor.getUser());

            auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                    "RED_CASE_MANUAL_APPROVED", "EXAM_TICKET", String.valueOf(ticket.getId()),
                    "Duyệt thủ công (" + effectiveMethod + ") SV " + ticket.getStudent().getStudentCode()
                            + ": " + trimmedReason, request);
        } else if ("REJECT".equalsIgnoreCase(action)) {
            ticket.setStatus(TicketStatus.MANUAL_REJECTED);
            examTicketRepository.save(ticket);

            recordIncident(ticket.getRoomSession(), ticket, IncidentType.IMPERSONATION_SUSPECTED,
                    IncidentSeverity.HIGH,
                    "Từ chối vào phòng SV " + ticket.getStudent().getStudentCode() + ": " + trimmedReason,
                    "Từ chối dự thi, giữ biên bản đối chiếu", proctor.getUser());

            notificationService.notifyStaff(
                    "Từ chối thí sinh ca Đỏ - Phòng " + ticket.getRoomSession().getRoom().getRoomCode(),
                    "Giám thị " + proctor.getUser().getFullName() + " đã từ chối SV "
                            + ticket.getStudent().getStudentCode() + ": " + trimmedReason
            );

            auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                    "RED_CASE_MANUAL_REJECTED", "EXAM_TICKET", String.valueOf(ticket.getId()),
                    "Từ chối ca Đỏ SV " + ticket.getStudent().getStudentCode() + ": " + trimmedReason, request);
        } else {
            throw new IllegalArgumentException("Hành động không hợp lệ (chỉ nhận APPROVE hoặc REJECT).");
        }
    }

    @Transactional(readOnly = true)
    public FaceProfileService.DecryptedPhoto readStudentPhotoForProctor(Long roomSessionId, Long ticketId, Proctor proctor) {
        requireCheckedInAssignment(roomSessionId, proctor);
        ExamTicket ticket = examTicketRepository.findById(ticketId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy vé #" + ticketId));
        if (!ticket.getRoomSession().getId().equals(roomSessionId)) {
            throw new SecurityException("Vé không thuộc phòng thi của bạn.");
        }
        FaceProfile profile = faceProfileService.getActiveApprovedProfile(ticket.getStudent().getId())
                .orElseThrow(() -> new IllegalArgumentException("Sinh viên chưa có ảnh thẻ được duyệt."));
        return faceProfileService.readDecryptedPhotoForStaff(profile.getId());
    }

    public ProctorAssignment requireCheckedInAssignment(Long roomSessionId, Proctor proctor) {
        ProctorAssignment assignment = proctorAssignmentRepository
                .findByRoomSessionIdAndProctorId(roomSessionId, proctor.getId())
                .orElseThrow(() -> new SecurityException("Bạn không có quyền thao tác ở phòng thi này."));
        if (assignment.getCheckinStatus() != ProctorCheckinStatus.CHECKED_IN) {
            throw new IllegalStateException("Giám thị cần check-in ca thi trước khi mở hoặc thao tác trạm quét.");
        }
        return assignment;
    }

    public ExamRoomSession requireOpenStation(Long roomSessionId, Proctor proctor) {
        ExamRoomSession session = requireCheckedInAssignment(roomSessionId, proctor).getRoomSession();
        if (session.getStationStatus() != StationStatus.OPEN) {
            throw new IllegalStateException("Trạm quét hiện đang ở trạng thái: " + session.getStationStatus().getDisplayName());
        }
        return session;
    }

    private void restoreBeforeVerification(ExamTicket ticket) {
        ticket.setStatus(ticket.getRetryCount() > 0 ? TicketStatus.RETRY_YELLOW : TicketStatus.ISSUED);
    }

    private void clearActiveSession(ExamTicket ticket) {
        ticket.setActiveSessionToken(null);
        ticket.setActiveDeviceFingerprint(null);
        ticket.setSessionExpiresAt(null);
    }

    private void saveAttempt(ExamTicket ticket, AttemptType type, String sessionToken, User stationUser,
                             Double similarity, Double liveness, Double quality,
                             String decision, String reasonCode, int latencyMs) {
        VerificationAttempt attempt = new VerificationAttempt();
        attempt.setTicket(ticket);
        attempt.setRoomSession(ticket.getRoomSession());
        attempt.setAttemptType(type);
        attempt.setSessionToken(sessionToken);
        attempt.setStationUser(stationUser);
        attempt.setSimilarityScore(similarity);
        attempt.setLivenessScore(liveness);
        attempt.setQualityScore(quality);
        attempt.setThresholdMatch(appProperties.getFaceMatch().getThresholdGreen());
        attempt.setThresholdLiveness(appProperties.getFaceMatch().getThresholdLiveness());
        attempt.setDecision(decision);
        attempt.setReasonCode(reasonCode);
        attempt.setLatencyMs(latencyMs);
        verificationAttemptRepository.save(attempt);
    }

    public Incident recordIncident(ExamRoomSession roomSession, ExamTicket ticket, IncidentType type,
                                   IncidentSeverity severity, String description, String actionTaken, User reportedBy) {
        Incident inc = new Incident();
        inc.setRoomSession(roomSession);
        inc.setTicket(ticket);
        inc.setIncidentType(type);
        inc.setSeverity(severity);
        inc.setDescription(description);
        inc.setActionTaken(actionTaken);
        inc.setReportedBy(reportedBy);
        return incidentRepository.save(inc);
    }
}
