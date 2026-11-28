package com.exam.service;

import com.exam.config.AppProperties;
import com.exam.model.*;
import com.exam.repository.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class OperationsService {

    public record RecheckVerifyResponse(
            boolean ok,
            Long taskId,
            String status,
            String decision,
            String reasonCode,
            String message,
            Double similarity,
            Double livenessScore,
            Double qualityScore,
            int latencyMs
    ) {
    }

    public record MonitorRow(
            Long roomSessionId,
            String examCode,
            String shiftCode,
            String examDate,
            String timeWindow,
            String roomCode,
            String subjectCode,
            String stationStatus,
            String stationStatusDisplay,
            String proctorSummary,
            int totalAssigned,
            int totalCheckedIn,
            int totalRedFlagged,
            int totalRejected,
            long incidentCount,
            long recheckCount,
            long recheckRedCount,
            String reportStatus,
            String reportStatusDisplay,
            Long reportId
    ) {
    }

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ExamRoomSessionRepository examRoomSessionRepository;
    private final ExamTicketRepository examTicketRepository;
    private final ProctorAssignmentRepository proctorAssignmentRepository;
    private final IncidentRepository incidentRepository;
    private final RecheckTaskRepository recheckTaskRepository;
    private final RoomReportRepository roomReportRepository;
    private final VerificationAttemptRepository verificationAttemptRepository;
    private final ScanStationService scanStationService;
    private final FaceProfileService faceProfileService;
    private final FaceMatchingService faceMatchingService;
    private final NotificationService notificationService;
    private final AuditLogService auditLogService;
    private final AppProperties appProperties;

    public OperationsService(ExamRoomSessionRepository examRoomSessionRepository,
                             ExamTicketRepository examTicketRepository,
                             ProctorAssignmentRepository proctorAssignmentRepository,
                             IncidentRepository incidentRepository,
                             RecheckTaskRepository recheckTaskRepository,
                             RoomReportRepository roomReportRepository,
                             VerificationAttemptRepository verificationAttemptRepository,
                             ScanStationService scanStationService,
                             FaceProfileService faceProfileService,
                             FaceMatchingService faceMatchingService,
                             NotificationService notificationService,
                             AuditLogService auditLogService,
                             AppProperties appProperties) {
        this.examRoomSessionRepository = examRoomSessionRepository;
        this.examTicketRepository = examTicketRepository;
        this.proctorAssignmentRepository = proctorAssignmentRepository;
        this.incidentRepository = incidentRepository;
        this.recheckTaskRepository = recheckTaskRepository;
        this.roomReportRepository = roomReportRepository;
        this.verificationAttemptRepository = verificationAttemptRepository;
        this.scanStationService = scanStationService;
        this.faceProfileService = faceProfileService;
        this.faceMatchingService = faceMatchingService;
        this.notificationService = notificationService;
        this.auditLogService = auditLogService;
        this.appProperties = appProperties;
    }

    @Transactional(readOnly = true)
    public List<RecheckTask> listRoomRechecks(Long roomSessionId) {
        return recheckTaskRepository.findByRoomSessionIdOrderBySelectedAtDesc(roomSessionId);
    }

    @Transactional(readOnly = true)
    public List<ExamTicket> listRecheckEligibleTickets(Long roomSessionId) {
        return examTicketRepository.findByRoomSessionIdOrderBySeatNumberAscIdAsc(roomSessionId).stream()
                .filter(t -> t.getStatus().isCheckedIn()
                        && t.getVerifiedMethod() != VerifiedMethod.NO_FACE_BYPASS
                        && faceProfileService.getActiveApprovedProfile(t.getStudent().getId()).isPresent())
                .toList();
    }

    @Transactional
    public List<RecheckTask> generateRandomRechecks(Long roomSessionId, int requestedCount,
                                                    Proctor proctor, HttpServletRequest request) {
        ExamRoomSession session = scanStationService.requireCheckedInAssignment(roomSessionId, proctor).getRoomSession();
        if (session.getStationStatus() == StationStatus.NOT_STARTED || session.getStationStatus() == StationStatus.CLOSED) {
            throw new IllegalStateException("Chỉ có thể chọn quét lại khi phòng thi đang Mở hoặc Tạm dừng.");
        }

        int count = Math.max(1, Math.min(requestedCount, 10));
        List<ExamTicket> eligible = listRecheckEligibleTickets(roomSessionId).stream()
                .filter(t -> !recheckTaskRepository.existsByTicketIdAndStatus(t.getId(), RecheckStatus.PENDING))
                .toList();
        if (eligible.isEmpty()) {
            throw new IllegalArgumentException("Không có thí sinh đủ điều kiện quét lại (phải đã điểm danh bằng khuôn mặt và chưa có yêu cầu chờ).");
        }

        Set<Long> previouslyRecheckedTicketIds = recheckTaskRepository.findByRoomSessionIdOrderBySelectedAtDesc(roomSessionId)
                .stream()
                .map(rt -> rt.getTicket().getId())
                .collect(Collectors.toSet());

        List<ExamTicket> fresh = new ArrayList<>();
        List<ExamTicket> previous = new ArrayList<>();
        for (ExamTicket t : eligible) {
            if (previouslyRecheckedTicketIds.contains(t.getId())) {
                previous.add(t);
            } else {
                fresh.add(t);
            }
        }
        Collections.shuffle(fresh, SECURE_RANDOM);
        Collections.shuffle(previous, SECURE_RANDOM);

        List<ExamTicket> ordered = new ArrayList<>(fresh);
        ordered.addAll(previous);
        List<ExamTicket> picked = ordered.subList(0, Math.min(count, ordered.size()));

        List<RecheckTask> created = new ArrayList<>();
        for (ExamTicket ticket : picked) {
            RecheckTask task = new RecheckTask();
            task.setRoomSession(session);
            task.setTicket(ticket);
            task.setTriggerType(RecheckTriggerType.RANDOM);
            task.setStatus(RecheckStatus.PENDING);
            task.setNote("Chọn ngẫu nhiên kiểm tra lại trong phòng thi (không cần QR)");
            task.setProctorUser(proctor.getUser());
            created.add(recheckTaskRepository.save(task));
        }

        auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                "CREATE_RANDOM_RECHECK", "EXAM_ROOM_SESSION", String.valueOf(roomSessionId),
                "Tạo " + created.size() + " lượt quét lại ngẫu nhiên (không dùng QR) tại phòng "
                        + session.getRoom().getRoomCode(), request);
        return created;
    }

    @Transactional
    public RecheckTask flagSuspiciousRecheck(Long roomSessionId, Long ticketId, String reason,
                                             Proctor proctor, HttpServletRequest request) {
        ExamRoomSession session = scanStationService.requireCheckedInAssignment(roomSessionId, proctor).getRoomSession();
        if (session.getStationStatus() == StationStatus.NOT_STARTED || session.getStationStatus() == StationStatus.CLOSED) {
            throw new IllegalStateException("Chỉ có thể đánh dấu quét lại khi phòng thi đang Mở hoặc Tạm dừng.");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Vui lòng nhập lý do nghi ngờ khi đánh dấu quét lại.");
        }

        ExamTicket ticket = examTicketRepository.findById(ticketId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy vé #" + ticketId));
        if (!ticket.getRoomSession().getId().equals(roomSessionId)) {
            throw new SecurityException("Thí sinh không thuộc phòng thi này.");
        }
        if (!ticket.getStatus().isCheckedIn()) {
            throw new IllegalArgumentException("Thí sinh chưa hoàn tất điểm danh vào phòng, chưa thể chọn quét lại.");
        }
        if (ticket.getVerifiedMethod() == VerifiedMethod.NO_FACE_BYPASS) {
            throw new IllegalArgumentException("Thí sinh thuộc nhóm không sử dụng nhận diện khuôn mặt.");
        }
        if (faceProfileService.getActiveApprovedProfile(ticket.getStudent().getId()).isEmpty()) {
            throw new IllegalArgumentException("Sinh viên chưa có ảnh thẻ khuôn mặt hiệu lực để đối chiếu lại.");
        }
        if (recheckTaskRepository.existsByTicketIdAndStatus(ticket.getId(), RecheckStatus.PENDING)) {
            throw new IllegalArgumentException("Thí sinh này đang có yêu cầu quét lại chờ xử lý.");
        }

        RecheckTask task = new RecheckTask();
        task.setRoomSession(session);
        task.setTicket(ticket);
        task.setTriggerType(RecheckTriggerType.SUSPICIOUS_MANUAL);
        task.setStatus(RecheckStatus.PENDING);
        task.setNote(reason.trim());
        task.setProctorUser(proctor.getUser());
        RecheckTask saved = recheckTaskRepository.save(task);

        auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                "CREATE_SUSPICIOUS_RECHECK", "RECHECK_TASK", String.valueOf(saved.getId()),
                "Đánh dấu nghi ngờ quét lại (không QR) SV " + ticket.getStudent().getStudentCode()
                        + ": " + reason.trim(), request);
        return saved;
    }

    @Transactional
    public void skipRecheck(Long roomSessionId, Long taskId, String reason,
                            Proctor proctor, HttpServletRequest request) {
        scanStationService.requireCheckedInAssignment(roomSessionId, proctor);
        RecheckTask task = recheckTaskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy lượt quét lại #" + taskId));
        if (!task.getRoomSession().getId().equals(roomSessionId)) {
            throw new SecurityException("Lượt quét lại không thuộc phòng thi của bạn.");
        }
        if (task.getStatus() != RecheckStatus.PENDING) {
            throw new IllegalStateException("Lượt quét lại đã hoàn thành hoặc bỏ qua.");
        }
        String note = (reason == null || reason.isBlank()) ? "Giám thị bỏ qua" : reason.trim();
        task.setStatus(RecheckStatus.SKIPPED);
        task.setCompletedAt(Instant.now());
        task.setNote((task.getNote() == null ? "" : task.getNote() + " | ") + "Bỏ qua: " + note);
        recheckTaskRepository.save(task);

        auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                "SKIP_RECHECK_TASK", "RECHECK_TASK", String.valueOf(taskId),
                "Bỏ qua lượt quét lại SV " + task.getTicket().getStudent().getStudentCode() + ": " + note, request);
    }

    @Transactional
    public RecheckVerifyResponse verifyRecheckWithoutQr(Long roomSessionId, Long taskId, Proctor proctor,
                                                      byte[] liveImageBytes, String filename,
                                                      HttpServletRequest request) {
        ExamRoomSession session = scanStationService.requireCheckedInAssignment(roomSessionId, proctor).getRoomSession();
        if (session.getStationStatus() == StationStatus.NOT_STARTED || session.getStationStatus() == StationStatus.CLOSED) {
            throw new IllegalStateException("Trạm phòng thi đang ở trạng thái "
                    + session.getStationStatus().getDisplayName() + ", không thể quét lại.");
        }

        RecheckTask task = recheckTaskRepository.findById(taskId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy lượt quét lại #" + taskId));
        if (!task.getRoomSession().getId().equals(roomSessionId)) {
            throw new SecurityException("Lượt quét lại không thuộc phòng thi của bạn.");
        }
        if (task.getStatus() != RecheckStatus.PENDING) {
            throw new IllegalStateException("Lượt quét lại đã xử lý trước đó: " + task.getStatus().getDisplayName());
        }

        ExamTicket ticket = examTicketRepository.findByIdForUpdate(task.getTicket().getId())
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy vé thí sinh."));
        if (!ticket.getStatus().isCheckedIn()) {
            throw new IllegalStateException("Trạng thái vé hiện tại không hợp lệ để quét lại.");
        }
        if (ticket.getVerifiedMethod() == VerifiedMethod.NO_FACE_BYPASS) {
            throw new IllegalStateException("Thí sinh thuộc diện không quét khuôn mặt.");
        }

        AttemptType attemptType = task.getTriggerType() == RecheckTriggerType.RANDOM
                ? AttemptType.RANDOM_RECHECK
                : AttemptType.SUSPICIOUS_RECHECK;

        // Quét lại trong phòng không có QR, truyền retryCount = 1 để áp ngưỡng nghiêm ngặt (không tách nhánh Vàng)
        FaceMatchingService.MatchOutcome outcome =
                faceMatchingService.verifyStudentFace(ticket.getStudent(), liveImageBytes, filename, 1);

        VerificationAttempt attempt = new VerificationAttempt();
        attempt.setTicket(ticket);
        attempt.setRoomSession(session);
        attempt.setAttemptType(attemptType);
        attempt.setSessionToken("RECHECK-" + task.getId());
        attempt.setStationUser(proctor.getUser());
        attempt.setSimilarityScore(outcome.similarity());
        attempt.setLivenessScore(outcome.livenessScore());
        attempt.setQualityScore(outcome.qualityScore());
        attempt.setThresholdMatch(appProperties.getFaceMatch().getThresholdGreen());
        attempt.setThresholdLiveness(appProperties.getFaceMatch().getThresholdLiveness());
        attempt.setDecision(outcome.decision().name());
        attempt.setReasonCode(outcome.reasonCode());
        attempt.setLatencyMs(outcome.latencyMs());
        verificationAttemptRepository.save(attempt);

        if (outcome.decision() == FaceMatchingService.MatchDecision.ERROR) {
            return new RecheckVerifyResponse(false, task.getId(), task.getStatus().name(),
                    outcome.decision().name(), outcome.reasonCode(), outcome.message(),
                    outcome.similarity(), outcome.livenessScore(), outcome.qualityScore(), outcome.latencyMs());
        }

        if (outcome.decision() == FaceMatchingService.MatchDecision.GREEN) {
            task.setStatus(RecheckStatus.COMPLETED_GREEN);
            task.setCompletedAt(Instant.now());
            recheckTaskRepository.save(task);

            auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                    "RECHECK_PASSED_GREEN", "RECHECK_TASK", String.valueOf(task.getId()),
                    "Quét lại không QR ĐẠT SV " + ticket.getStudent().getStudentCode()
                            + " (" + task.getTriggerType().name() + ", sim=" + outcome.similarity() + ")",
                    request);

            return new RecheckVerifyResponse(true, task.getId(), task.getStatus().name(),
                    outcome.decision().name(), outcome.reasonCode(),
                    "Quét lại ĐẠT - Khớp đúng thí sinh " + ticket.getStudent().getStudentCode() + ".",
                    outcome.similarity(), outcome.livenessScore(), outcome.qualityScore(), outcome.latencyMs());
        }

        task.setStatus(RecheckStatus.COMPLETED_RED);
        task.setCompletedAt(Instant.now());
        recheckTaskRepository.save(task);

        IncidentType incType = "SPOOF_SUSPECTED".equals(outcome.reasonCode())
                ? IncidentType.SPOOF_ATTEMPT
                : IncidentType.IMPERSONATION_SUSPECTED;
        String desc = "Cảnh báo quét lại không khớp (" + task.getTriggerType().getDisplayName() + ") SV "
                + ticket.getStudent().getStudentCode() + " - " + ticket.getStudent().getUser().getFullName()
                + " (reason=" + outcome.reasonCode() + ", sim=" + outcome.similarity()
                + ", liveness=" + outcome.livenessScore() + ")";
        scanStationService.recordIncident(session, ticket, incType, IncidentSeverity.CRITICAL,
                desc, "Đã lập cảnh báo khẩn, yêu cầu giám thị và khảo thí kiểm tra ngay tại chỗ ngồi "
                        + ticket.getSeatNumber(), proctor.getUser());

        notificationService.notifyStaff(
                "Cảnh báo NGHI THI HỘ khi quét lại - Phòng " + session.getRoom().getRoomCode(),
                "Ca " + session.getShift().getShiftCode() + " (" + session.getShift().getExamDate() + "): "
                        + desc + ". Giám thị thực hiện: " + proctor.getUser().getFullName() + ".");

        auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                "RECHECK_FAILED_RED", "RECHECK_TASK", String.valueOf(task.getId()),
                desc, request);

        return new RecheckVerifyResponse(false, task.getId(), task.getStatus().name(),
                outcome.decision().name(), outcome.reasonCode(),
                "CẢNH BÁO ĐỎ: Khuôn mặt quét lại KHÔNG KHỚP! Đã lập sự cố CRITICAL và gửi thông báo tới Khảo thí.",
                outcome.similarity(), outcome.livenessScore(), outcome.qualityScore(), outcome.latencyMs());
    }

    @Transactional
    public Incident reportManualIncident(Long roomSessionId, Long ticketId, IncidentType incidentType,
                                         IncidentSeverity severity, String description, String actionTaken,
                                         Proctor proctor, HttpServletRequest request) {
        ExamRoomSession session = scanStationService.requireCheckedInAssignment(roomSessionId, proctor).getRoomSession();
        if (incidentType == null) {
            throw new IllegalArgumentException("Vui lòng chọn loại sự cố.");
        }
        if (severity == null) {
            severity = IncidentSeverity.MEDIUM;
        }
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("Vui lòng nhập mô tả chi tiết sự cố.");
        }

        ExamTicket ticket = null;
        if (ticketId != null) {
            ticket = examTicketRepository.findById(ticketId)
                    .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy vé thí sinh #" + ticketId));
            if (!ticket.getRoomSession().getId().equals(roomSessionId)) {
                throw new SecurityException("Thí sinh không thuộc phòng thi này.");
            }
        }

        Incident saved = scanStationService.recordIncident(session, ticket, incidentType, severity,
                description.trim(), actionTaken == null ? null : actionTaken.trim(), proctor.getUser());

        if (severity == IncidentSeverity.HIGH || severity == IncidentSeverity.CRITICAL) {
            notificationService.notifyStaff(
                    "Sự cố mức " + severity.name() + " - Phòng " + session.getRoom().getRoomCode(),
                    "Phòng " + session.getRoom().getRoomCode() + " (" + session.getShift().getShiftCode()
                            + "): [" + incidentType.getDisplayName() + "] " + description.trim());
        }

        auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                "REPORT_INCIDENT", "INCIDENT", String.valueOf(saved.getId()),
                "Phòng " + session.getRoom().getRoomCode() + " [" + incidentType.name() + "/" + severity.name()
                        + "]: " + description.trim(), request);
        return saved;
    }

    @Transactional(readOnly = true)
    public RoomReport previewRoomReport(Long roomSessionId, Proctor proctor) {
        ExamRoomSession session;
        if (proctor != null) {
            ProctorAssignment assignment = proctorAssignmentRepository
                    .findByRoomSessionIdAndProctorId(roomSessionId, proctor.getId())
                    .orElseThrow(() -> new SecurityException("Bạn không được phân công phòng thi này."));
            session = assignment.getRoomSession();
        } else {
            session = examRoomSessionRepository.findById(roomSessionId)
                    .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy phòng-ca #" + roomSessionId));
        }
        RoomReport report = roomReportRepository.findByRoomSessionId(roomSessionId).orElseGet(() -> {
            RoomReport draft = new RoomReport();
            draft.setRoomSession(session);
            draft.setStatus(RoomReportStatus.DRAFT);
            return draft;
        });
        if (report.getStatus() != RoomReportStatus.LOCKED) {
            populateReportStats(report, roomSessionId);
        }
        return report;
    }

    @Transactional
    public RoomReport confirmRoomReport(Long roomSessionId, String summaryNote, Proctor proctor, HttpServletRequest request) {
        ExamRoomSession session = scanStationService.requireCheckedInAssignment(roomSessionId, proctor).getRoomSession();
        RoomReport report = roomReportRepository.findByRoomSessionId(roomSessionId).orElseGet(() -> {
            RoomReport draft = new RoomReport();
            draft.setRoomSession(session);
            return draft;
        });
        if (report.getStatus() == RoomReportStatus.LOCKED) {
            throw new IllegalStateException("Biên bản phòng thi đã được Khảo thí chốt, không thể chỉnh sửa.");
        }

        populateReportStats(report, roomSessionId);
        report.setSummaryNote(summaryNote == null ? null : summaryNote.trim());
        report.setConfirmedByProctor(proctor.getUser());
        report.setConfirmedAt(Instant.now());
        report.setStatus(RoomReportStatus.CONFIRMED);
        RoomReport saved = roomReportRepository.save(report);

        notificationService.notifyStaff(
                "Biên bản phòng " + session.getRoom().getRoomCode() + " đã xác nhận",
                "Giám thị " + proctor.getUser().getFullName() + " đã xác nhận biên bản phòng "
                        + session.getRoom().getRoomCode() + " (" + session.getShift().getShiftCode()
                        + "): Xanh=" + saved.getTotalCheckedInGreen()
                        + ", Thủ công=" + saved.getTotalManualApproved()
                        + ", Vắng/Từ chối=" + saved.getTotalRejectedOrAbsent()
                        + ", Sự cố=" + saved.getTotalIncidents() + ".");

        auditLogService.record(proctor.getUser(), proctor.getUser().getUsername(),
                "CONFIRM_ROOM_REPORT", "ROOM_REPORT", String.valueOf(saved.getId()),
                "Xác nhận biên bản phòng " + session.getRoom().getRoomCode() + " ca "
                        + session.getShift().getShiftCode(), request);
        return saved;
    }

    @Transactional
    public RoomReport lockRoomReport(Long reportId, User staff, HttpServletRequest request) {
        RoomReport report = roomReportRepository.findById(reportId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy biên bản #" + reportId));
        if (report.getStatus() == RoomReportStatus.DRAFT) {
            throw new IllegalStateException("Cần giám thị xác nhận biên bản trước khi Khảo thí chốt.");
        }
        if (report.getStatus() == RoomReportStatus.LOCKED) {
            throw new IllegalStateException("Biên bản này đã được chốt trước đó.");
        }
        report.setStatus(RoomReportStatus.LOCKED);
        RoomReport saved = roomReportRepository.save(report);

        auditLogService.record(staff, staff.getUsername(),
                "LOCK_ROOM_REPORT", "ROOM_REPORT", String.valueOf(saved.getId()),
                "Khảo thí chốt biên bản phòng " + saved.getRoomSession().getRoom().getRoomCode()
                        + " ca " + saved.getRoomSession().getShift().getShiftCode(), request);
        return saved;
    }

    @Transactional(readOnly = true)
    public List<MonitorRow> listMonitorRows(Long examId) {
        List<ExamRoomSession> sessions = examId == null
                ? examRoomSessionRepository.findAllByOrderByShiftExamDateDescShiftStartTimeAscRoomRoomCodeAsc()
                : examRoomSessionRepository.findByShiftExamIdOrderByShiftExamDateAscShiftStartTimeAscRoomRoomCodeAsc(examId);

        List<MonitorRow> rows = new ArrayList<>();
        for (ExamRoomSession rs : sessions) {
            List<ExamTicket> tickets = examTicketRepository.findByRoomSessionIdOrderBySeatNumberAscIdAsc(rs.getId());
            int assigned = 0;
            int checkedIn = 0;
            int redFlagged = 0;
            int rejected = 0;
            for (ExamTicket t : tickets) {
                if (t.getStatus() == TicketStatus.REVOKED) {
                    continue;
                }
                assigned++;
                if (t.getStatus().isCheckedIn()) {
                    checkedIn++;
                } else if (t.getStatus() == TicketStatus.FLAGGED_RED) {
                    redFlagged++;
                } else if (t.getStatus() == TicketStatus.MANUAL_REJECTED) {
                    rejected++;
                }
            }

            List<ProctorAssignment> assigns = proctorAssignmentRepository
                    .findByRoomSessionIdOrderByRoleInRoomAscIdAsc(rs.getId());
            String proctorSummary = assigns.stream()
                    .filter(a -> a.getCheckinStatus() != ProctorCheckinStatus.REPLACED)
                    .map(a -> a.getProctor().getProctorCode()
                            + (a.getCheckinStatus() == ProctorCheckinStatus.CHECKED_IN ? " (Đã đến)" : " (Chờ)"))
                    .collect(Collectors.joining(", "));
            if (proctorSummary.isBlank()) {
                proctorSummary = "Chưa phân công";
            }

            long incidents = incidentRepository.countByRoomSessionId(rs.getId());
            List<RecheckTask> rechecks = recheckTaskRepository.findByRoomSessionIdOrderBySelectedAtDesc(rs.getId());
            long recheckCount = rechecks.size();
            long recheckRedCount = rechecks.stream()
                    .filter(r -> r.getStatus() == RecheckStatus.COMPLETED_RED)
                    .count();

            Optional<RoomReport> reportOpt = roomReportRepository.findByRoomSessionId(rs.getId());
            String reportStatus = reportOpt.map(r -> r.getStatus().name()).orElse("NONE");
            String reportStatusDisplay = reportOpt.map(r -> r.getStatus().getDisplayName()).orElse("Chưa lập");
            Long reportId = reportOpt.map(RoomReport::getId).orElse(null);

            ExamShift shift = rs.getShift();
            rows.add(new MonitorRow(
                    rs.getId(),
                    shift.getExam().getExamCode(),
                    shift.getShiftCode(),
                    shift.getExamDate().toString(),
                    shift.getStartTime() + "-" + shift.getEndTime(),
                    rs.getRoom().getRoomCode(),
                    shift.getSubject().getSubjectCode(),
                    rs.getStationStatus().name(),
                    rs.getStationStatus().getDisplayName(),
                    proctorSummary,
                    assigned,
                    checkedIn,
                    redFlagged,
                    rejected,
                    incidents,
                    recheckCount,
                    recheckRedCount,
                    reportStatus,
                    reportStatusDisplay,
                    reportId
            ));
        }
        return rows;
    }

    @Transactional(readOnly = true)
    public List<Incident> listIncidents(Long examId) {
        List<Incident> all = incidentRepository.findAllByOrderByCreatedAtDesc();
        if (examId == null) {
            return all;
        }
        return all.stream()
                .filter(i -> i.getRoomSession().getShift().getExam().getId().equals(examId))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<RoomReport> listSavedReports(Long examId) {
        if (examId == null) {
            return roomReportRepository.findAllByOrderByRoomSessionShiftExamDateDescRoomSessionRoomRoomCodeAsc();
        }
        return roomReportRepository.findByRoomSessionShiftExamIdOrderByRoomSessionShiftExamDateDescRoomSessionRoomRoomCodeAsc(examId);
    }

    @Transactional(readOnly = true)
    public byte[] exportReportsCsv(Long examId) {
        List<ExamRoomSession> sessions = examId == null
                ? examRoomSessionRepository.findAllByOrderByShiftExamDateDescShiftStartTimeAscRoomRoomCodeAsc()
                : examRoomSessionRepository.findByShiftExamIdOrderByShiftExamDateAscShiftStartTimeAscRoomRoomCodeAsc(examId);

        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF');
        sb.append("KyThi,MonThi,CaThi,NgayThi,GioThi,Phong,TrangThaiBienBan,TongPhanCong,XanhTuDong,DuyetThuCong,VangHoacTuChoi,SuCo,QuetLai,GiamThiXacNhan,GhiChu\n");
        for (ExamRoomSession rs : sessions) {
            RoomReport r = previewRoomReport(rs.getId(), null);
            ExamShift shift = rs.getShift();
            sb.append(csv(shift.getExam().getExamCode())).append(',')
                    .append(csv(shift.getSubject().getSubjectCode() + " - " + shift.getSubject().getName())).append(',')
                    .append(csv(shift.getShiftCode())).append(',')
                    .append(csv(shift.getExamDate().toString())).append(',')
                    .append(csv(shift.getStartTime() + "-" + shift.getEndTime())).append(',')
                    .append(csv(rs.getRoom().getRoomCode())).append(',')
                    .append(csv(r.getStatus().getDisplayName())).append(',')
                    .append(r.getTotalAssigned()).append(',')
                    .append(r.getTotalCheckedInGreen()).append(',')
                    .append(r.getTotalManualApproved()).append(',')
                    .append(r.getTotalRejectedOrAbsent()).append(',')
                    .append(r.getTotalIncidents()).append(',')
                    .append(r.getTotalRechecks()).append(',')
                    .append(csv(r.getConfirmedByProctor() == null ? "" : r.getConfirmedByProctor().getFullName())).append(',')
                    .append(csv(r.getSummaryNote() == null ? "" : r.getSummaryNote()))
                    .append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private void populateReportStats(RoomReport report, Long roomSessionId) {
        List<ExamTicket> tickets = examTicketRepository.findByRoomSessionIdOrderBySeatNumberAscIdAsc(roomSessionId);
        int assigned = 0;
        int green = 0;
        int manual = 0;
        int rejectedOrAbsent = 0;
        for (ExamTicket t : tickets) {
            if (t.getStatus() == TicketStatus.REVOKED) {
                continue;
            }
            assigned++;
            if (t.getStatus() == TicketStatus.VERIFIED_GREEN) {
                green++;
            } else if (t.getStatus() == TicketStatus.MANUAL_APPROVED) {
                manual++;
            } else {
                rejectedOrAbsent++;
            }
        }
        report.setTotalAssigned(assigned);
        report.setTotalCheckedInGreen(green);
        report.setTotalManualApproved(manual);
        report.setTotalRejectedOrAbsent(rejectedOrAbsent);
        report.setTotalIncidents((int) incidentRepository.countByRoomSessionId(roomSessionId));
        report.setTotalRechecks((int) recheckTaskRepository.countByRoomSessionId(roomSessionId));
    }

    private String csv(String value) {
        if (value == null) {
            return "";
        }
        String escaped = value.replace("\"", "\"\"");
        return "\"" + escaped + "\"";
    }
}
