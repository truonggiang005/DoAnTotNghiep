package com.exam.service;

import com.exam.model.*;
import com.exam.repository.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;

@Service
public class ScheduleService {

    private static final EnumSet<ProctorCheckinStatus> ACTIVE_PROCTOR_STATUSES =
            EnumSet.of(ProctorCheckinStatus.ASSIGNED, ProctorCheckinStatus.CHECKED_IN);
    private static final EnumSet<TicketStatus> INACTIVE_TICKET_STATUSES =
            EnumSet.of(TicketStatus.REVOKED, TicketStatus.EXPIRED);

    public record SolveSummary(
            String solverStatus,
            int solveTimeMs,
            int scheduledTicketsCount,
            int unassignedCount,
            int assignedProctorsCount,
            int understaffedRoomsCount,
            List<String> warnings
    ) {
    }

    public record SubstituteCandidate(
            Proctor proctor,
            long shiftsOnSameDay,
            long totalActiveShifts,
            boolean sameDepartment,
            String reason
    ) {
    }

    private final ExamRepository examRepository;
    private final ExamShiftRepository examShiftRepository;
    private final RoomRepository roomRepository;
    private final ExamRegistrationRepository examRegistrationRepository;
    private final ExamTicketRepository examTicketRepository;
    private final ProctorRepository proctorRepository;
    private final ProctorAssignmentRepository proctorAssignmentRepository;
    private final TicketService ticketService;
    private final PythonFaceClient pythonFaceClient;
    private final NotificationService notificationService;
    private final AuditLogService auditLogService;

    public ScheduleService(ExamRepository examRepository,
                           ExamShiftRepository examShiftRepository,
                           RoomRepository roomRepository,
                           ExamRegistrationRepository examRegistrationRepository,
                           ExamTicketRepository examTicketRepository,
                           ProctorRepository proctorRepository,
                           ProctorAssignmentRepository proctorAssignmentRepository,
                           TicketService ticketService,
                           PythonFaceClient pythonFaceClient,
                           NotificationService notificationService,
                           AuditLogService auditLogService) {
        this.examRepository = examRepository;
        this.examShiftRepository = examShiftRepository;
        this.roomRepository = roomRepository;
        this.examRegistrationRepository = examRegistrationRepository;
        this.examTicketRepository = examTicketRepository;
        this.proctorRepository = proctorRepository;
        this.proctorAssignmentRepository = proctorAssignmentRepository;
        this.ticketService = ticketService;
        this.pythonFaceClient = pythonFaceClient;
        this.notificationService = notificationService;
        this.auditLogService = auditLogService;
    }

    @Transactional
    @SuppressWarnings("unchecked")
    public SolveSummary autoScheduleAndAssign(Long examId, User staff, HttpServletRequest request) {
        Exam exam = examRepository.findById(examId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy kỳ thi #" + examId));

        List<ExamShift> shifts = examShiftRepository.findByExamIdOrderByExamDateAscStartTimeAsc(examId);
        List<Room> rooms = roomRepository.findAllByOrderByRoomCodeAsc().stream().filter(Room::isActive).toList();
        List<Proctor> proctors = proctorRepository.search("").stream().filter(Proctor::isActive).toList();
        List<ExamRegistration> pendingRegs = examRegistrationRepository
                .findByExamIdOrderBySubjectSubjectCodeAscStudentStudentCodeAsc(examId)
                .stream()
                .filter(r -> r.getStatus() == RegistrationStatus.REGISTERED)
                .filter(r -> !examTicketRepository.existsActiveTicketForRegistration(r.getId(), INACTIVE_TICKET_STATUSES))
                .toList();

        if (shifts.isEmpty() || rooms.isEmpty()) {
            throw new IllegalArgumentException("Kỳ thi cần có ít nhất 1 ca thi và 1 phòng thi đang hoạt động.");
        }

        // Thu thập lịch bận sẵn có của sinh viên
        Set<Long> targetStudentIds = new HashSet<>();
        for (ExamRegistration r : pendingRegs) {
            targetStudentIds.add(r.getStudent().getId());
        }
        List<Map<String, Object>> busyIntervals = new ArrayList<>();
        for (Long sid : targetStudentIds) {
            for (ExamTicket t : examTicketRepository.findByStudentIdOrderByIssuedAtDesc(sid)) {
                if (!INACTIVE_TICKET_STATUSES.contains(t.getStatus())) {
                    ExamShift sh = t.getRoomSession().getShift();
                    busyIntervals.add(Map.of(
                            "student_id", sid,
                            "exam_date", sh.getExamDate().toString(),
                            "start_minute", toMinutes(sh.getStartTime()),
                            "end_minute", toMinutes(sh.getEndTime())
                    ));
                }
            }
        }

        // Thu thập số ghế đã chiếm và lịch giám thị đã phân công
        List<ExamRoomSession> existingSessions = ticketService.listRoomSessions(examId);
        List<Map<String, Object>> occupancyList = new ArrayList<>();
        for (ExamRoomSession rs : existingSessions) {
            long used = examTicketRepository.countByRoomSessionIdAndStatusNot(rs.getId(), TicketStatus.REVOKED);
            if (used > 0) {
                occupancyList.add(Map.of(
                        "shift_id", rs.getShift().getId(),
                        "room_id", rs.getRoom().getId(),
                        "used_seats", used
                ));
            }
        }

        List<Map<String, Object>> existingProctorAssigns = new ArrayList<>();
        for (ProctorAssignment pa : proctorAssignmentRepository.findByCheckinStatusIn(ACTIVE_PROCTOR_STATUSES)) {
            ExamShift sh = pa.getRoomSession().getShift();
            existingProctorAssigns.add(Map.of(
                    "proctor_id", pa.getProctor().getId(),
                    "shift_id", sh.getId(),
                    "room_id", pa.getRoomSession().getRoom().getId(),
                    "exam_date", sh.getExamDate().toString(),
                    "start_minute", toMinutes(sh.getStartTime()),
                    "end_minute", toMinutes(sh.getEndTime())
            ));
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("registrations", pendingRegs.stream().map(r -> Map.of(
                "registration_id", r.getId(),
                "student_id", r.getStudent().getId(),
                "subject_id", r.getSubject().getId()
        )).toList());
        payload.put("shifts", shifts.stream().map(s -> Map.of(
                "shift_id", s.getId(),
                "subject_id", s.getSubject().getId(),
                "exam_date", s.getExamDate().toString(),
                "start_minute", toMinutes(s.getStartTime()),
                "end_minute", toMinutes(s.getEndTime())
        )).toList());
        payload.put("rooms", rooms.stream().map(rm -> Map.of(
                "room_id", rm.getId(),
                "room_code", rm.getRoomCode(),
                "capacity", rm.getCapacity(),
                "required_proctors", rm.getRequiredProctors()
        )).toList());
        payload.put("existing_student_busy", busyIntervals);
        payload.put("existing_room_occupancy", occupancyList);
        payload.put("proctors", proctors.stream().map(p -> Map.of(
                "proctor_id", p.getId(),
                "max_shifts_per_day", p.getMaxShiftsPerDay()
        )).toList());
        payload.put("existing_proctor_assignments", existingProctorAssigns);

        Map<String, Object> solved = pythonFaceClient.solveSchedule(payload);
        String solverStatus = String.valueOf(solved.getOrDefault("status", "UNKNOWN"));
        int solveTimeMs = ((Number) solved.getOrDefault("solve_time_ms", 0)).intValue();

        List<Map<String, Object>> ticketItems = (List<Map<String, Object>>) solved.getOrDefault("ticket_assignments", List.of());
        List<Map<String, Object>> proctorItems = (List<Map<String, Object>>) solved.getOrDefault("proctor_assignments", List.of());
        List<Object> unassignedIds = (List<Object>) solved.getOrDefault("unassigned_registration_ids", List.of());
        List<Map<String, Object>> understaffed = (List<Map<String, Object>>) solved.getOrDefault("understaffed_rooms", List.of());

        Map<String, ExamRoomSession> sessionCache = new HashMap<>();
        int issuedCount = 0;
        for (Map<String, Object> item : ticketItems) {
            Long regId = ((Number) item.get("registration_id")).longValue();
            Long shiftId = ((Number) item.get("shift_id")).longValue();
            Long roomId = ((Number) item.get("room_id")).longValue();
            ExamRoomSession rs = sessionCache.computeIfAbsent(
                    shiftId + "_" + roomId,
                    k -> ticketService.ensureRoomSession(shiftId, roomId, staff, null)
            );
            ticketService.issueTicket(regId, rs.getId(), null, staff, null);
            issuedCount++;
        }

        Map<Long, Proctor> proctorById = new HashMap<>();
        for (Proctor p : proctors) {
            proctorById.put(p.getId(), p);
        }

        int proctorAssignedCount = 0;
        for (Map<String, Object> item : proctorItems) {
            Long proctorId = ((Number) item.get("proctor_id")).longValue();
            Long shiftId = ((Number) item.get("shift_id")).longValue();
            Long roomId = ((Number) item.get("room_id")).longValue();
            ExamRoomSession rs = sessionCache.computeIfAbsent(
                    shiftId + "_" + roomId,
                    k -> ticketService.ensureRoomSession(shiftId, roomId, staff, null)
            );
            if (proctorAssignmentRepository.findByRoomSessionIdAndProctorId(rs.getId(), proctorId).isPresent()) {
                continue;
            }
            long existingHere = proctorAssignmentRepository.findByRoomSessionIdOrderByRoleInRoomAscIdAsc(rs.getId())
                    .stream()
                    .filter(a -> ACTIVE_PROCTOR_STATUSES.contains(a.getCheckinStatus()))
                    .count();
            ProctorAssignment pa = new ProctorAssignment();
            pa.setRoomSession(rs);
            pa.setProctor(proctorById.get(proctorId));
            pa.setRoleInRoom(existingHere == 0 ? ProctorRoleInRoom.CHIEF : ProctorRoleInRoom.ASSISTANT);
            pa.setAssignmentSource(AssignmentSource.AUTO_ORTOOLS);
            pa.setCheckinStatus(ProctorCheckinStatus.ASSIGNED);
            proctorAssignmentRepository.save(pa);
            notificationService.notifyUser(
                    pa.getProctor().getUser(),
                    "Phân công coi thi - Phòng " + rs.getRoom().getRoomCode(),
                    "Bạn được phân công coi thi (" + pa.getRoleInRoom().getDisplayName() + ") tại phòng "
                            + rs.getRoom().getRoomCode() + ", ca " + rs.getShift().getShiftCode()
                            + " ngày " + rs.getShift().getExamDate()
                            + " (" + rs.getShift().getStartTime() + "-" + rs.getShift().getEndTime() + ")."
            );
            proctorAssignedCount++;
        }

        List<String> warnings = new ArrayList<>();
        if (!unassignedIds.isEmpty()) {
            warnings.add("Có " + unassignedIds.size() + " đăng ký chưa xếp được (do thiếu ca, hết chỗ hoặc trùng giờ thi).");
        }
        if (!understaffed.isEmpty()) {
            warnings.add("Có " + understaffed.size() + " phòng-ca chưa đủ số giám thị theo định mức.");
        }

        auditLogService.record(staff, staff.getUsername(), "AUTO_SCHEDULE_ORTOOLS", "EXAM", String.valueOf(examId),
                "OR-Tools (" + solverStatus + ", " + solveTimeMs + "ms): cấp " + issuedCount
                        + " vé, phân công " + proctorAssignedCount + " lượt giám thị", request);

        return new SolveSummary(
                solverStatus, solveTimeMs, issuedCount,
                unassignedIds.size(), proctorAssignedCount, understaffed.size(), warnings
        );
    }

    @Transactional
    public ProctorAssignment manualAssignProctor(Long roomSessionId, Long proctorId,
                                                 ProctorRoleInRoom role, User staff, HttpServletRequest request) {
        ExamRoomSession session = ticketService.listRoomSessions(null).stream()
                .filter(rs -> rs.getId().equals(roomSessionId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy phòng-ca #" + roomSessionId));
        Proctor proctor = proctorRepository.findById(proctorId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy giám thị #" + proctorId));
        validateProctorAvailability(proctor, session);

        ProctorAssignment assignment = proctorAssignmentRepository
                .findByRoomSessionIdAndProctorId(session.getId(), proctor.getId())
                .orElseGet(ProctorAssignment::new);
        assignment.setRoomSession(session);
        assignment.setProctor(proctor);
        assignment.setRoleInRoom(role == null ? ProctorRoleInRoom.CHIEF : role);
        assignment.setAssignmentSource(AssignmentSource.MANUAL);
        assignment.setCheckinStatus(ProctorCheckinStatus.ASSIGNED);
        assignment.setReplacedByProctor(null);
        ProctorAssignment saved = proctorAssignmentRepository.save(assignment);

        notificationService.notifyUser(
                proctor.getUser(),
                "Phân công coi thi - Phòng " + session.getRoom().getRoomCode(),
                "Bạn được phân công coi thi (" + saved.getRoleInRoom().getDisplayName() + ") tại phòng "
                        + session.getRoom().getRoomCode() + ", ca " + session.getShift().getShiftCode()
                        + " ngày " + session.getShift().getExamDate() + "."
        );

        auditLogService.record(staff, staff.getUsername(), "ASSIGN_PROCTOR_MANUAL",
                "PROCTOR_ASSIGNMENT", String.valueOf(saved.getId()),
                "Chỉnh tay phân công " + proctor.getProctorCode() + " phòng " + session.getRoom().getRoomCode(), request);
        return saved;
    }

    @Transactional
    public void removeAssignment(Long assignmentId, User staff, HttpServletRequest request) {
        ProctorAssignment pa = proctorAssignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy phân công #" + assignmentId));
        if (pa.getCheckinStatus() == ProctorCheckinStatus.CHECKED_IN) {
            throw new IllegalArgumentException("Giám thị đã check-in, hãy dùng chức năng Thay thế giám thị.");
        }
        String desc = pa.getProctor().getProctorCode() + " khỏi phòng " + pa.getRoomSession().getRoom().getRoomCode();
        proctorAssignmentRepository.delete(pa);
        auditLogService.record(staff, staff.getUsername(), "REMOVE_PROCTOR_ASSIGNMENT",
                "PROCTOR_ASSIGNMENT", String.valueOf(assignmentId), "Gỡ phân công " + desc, request);
    }

    @Transactional(readOnly = true)
    public List<SubstituteCandidate> suggestSubstitutes(Long assignmentId) {
        ProctorAssignment target = proctorAssignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy phân công #" + assignmentId));
        ExamRoomSession targetSession = target.getRoomSession();
        ExamShift targetShift = targetSession.getShift();
        String oldDept = target.getProctor().getDepartment();

        Set<Long> alreadyInRoom = new HashSet<>();
        for (ProctorAssignment existing : proctorAssignmentRepository.findByRoomSessionIdOrderByRoleInRoomAscIdAsc(targetSession.getId())) {
            if (ACTIVE_PROCTOR_STATUSES.contains(existing.getCheckinStatus()) || existing.getId().equals(assignmentId)) {
                alreadyInRoom.add(existing.getProctor().getId());
            }
        }

        List<SubstituteCandidate> candidates = new ArrayList<>();
        for (Proctor p : proctorRepository.search("")) {
            if (!p.isActive() || alreadyInRoom.contains(p.getId())) {
                continue;
            }
            List<ProctorAssignment> pActive = proctorAssignmentRepository
                    .findByProctorIdAndCheckinStatusIn(p.getId(), ACTIVE_PROCTOR_STATUSES);

            boolean conflict = pActive.stream().anyMatch(a -> shiftsOverlap(a.getRoomSession().getShift(), targetShift));
            if (conflict) {
                continue;
            }

            long sameDayCount = pActive.stream()
                    .filter(a -> a.getRoomSession().getShift().getExamDate().equals(targetShift.getExamDate()))
                    .count();
            if (sameDayCount >= p.getMaxShiftsPerDay()) {
                continue;
            }

            long totalExamShifts = pActive.stream()
                    .filter(a -> a.getRoomSession().getShift().getExam().getId().equals(targetShift.getExam().getId()))
                    .count();
            boolean sameDept = oldDept != null && p.getDepartment() != null
                    && oldDept.equalsIgnoreCase(p.getDepartment());
            String reason = "Rảnh khung giờ này (" + sameDayCount + "/" + p.getMaxShiftsPerDay() + " ca trong ngày"
                    + (sameDept ? ", cùng đơn vị" : "") + ")";
            candidates.add(new SubstituteCandidate(p, sameDayCount, totalExamShifts, sameDept, reason));
        }

        candidates.sort(Comparator
                .comparing(SubstituteCandidate::sameDepartment).reversed()
                .thenComparingLong(SubstituteCandidate::shiftsOnSameDay)
                .thenComparingLong(SubstituteCandidate::totalActiveShifts)
                .thenComparing(c -> c.proctor().getProctorCode()));
        return candidates;
    }

    @Transactional
    public ProctorAssignment replaceProctor(Long assignmentId, Long substituteProctorId, String reason,
                                            User staff, HttpServletRequest request) {
        ProctorAssignment oldAssign = proctorAssignmentRepository.findById(assignmentId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy phân công #" + assignmentId));
        if (oldAssign.getCheckinStatus() == ProctorCheckinStatus.REPLACED) {
            throw new IllegalArgumentException("Phân công này đã được thay thế trước đó.");
        }
        Proctor substitute = proctorRepository.findById(substituteProctorId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy giám thị thay thế #" + substituteProctorId));
        validateProctorAvailability(substitute, oldAssign.getRoomSession());

        String note = (reason == null || reason.isBlank()) ? "Đổi giám thị thay thế" : reason.trim();
        oldAssign.setCheckinStatus(ProctorCheckinStatus.REPLACED);
        oldAssign.setReplacedByProctor(substitute);
        oldAssign.setNote(note);
        proctorAssignmentRepository.save(oldAssign);

        ProctorAssignment newAssign = proctorAssignmentRepository
                .findByRoomSessionIdAndProctorId(oldAssign.getRoomSession().getId(), substitute.getId())
                .orElseGet(ProctorAssignment::new);
        newAssign.setRoomSession(oldAssign.getRoomSession());
        newAssign.setProctor(substitute);
        newAssign.setRoleInRoom(oldAssign.getRoleInRoom());
        newAssign.setAssignmentSource(AssignmentSource.SUBSTITUTE);
        newAssign.setCheckinStatus(ProctorCheckinStatus.ASSIGNED);
        newAssign.setReplacedByProctor(null);
        newAssign.setNote("Thay cho " + oldAssign.getProctor().getProctorCode() + ": " + note);
        ProctorAssignment saved = proctorAssignmentRepository.save(newAssign);

        notificationService.notifyUser(
                oldAssign.getProctor().getUser(),
                "Thay đổi phân công coi thi",
                "Phân công phòng " + oldAssign.getRoomSession().getRoom().getRoomCode()
                        + " ca " + oldAssign.getRoomSession().getShift().getShiftCode()
                        + " của bạn đã được thay bởi giám thị " + substitute.getProctorCode()
                        + " (" + note + ")."
        );
        notificationService.notifyUser(
                substitute.getUser(),
                "Phân công coi thi thay thế - Phòng " + oldAssign.getRoomSession().getRoom().getRoomCode(),
                "Bạn được điều động thay thế giám thị " + oldAssign.getProctor().getProctorCode()
                        + " tại phòng " + oldAssign.getRoomSession().getRoom().getRoomCode()
                        + ", ca " + oldAssign.getRoomSession().getShift().getShiftCode() + "."
        );

        auditLogService.record(staff, staff.getUsername(), "REPLACE_PROCTOR",
                "PROCTOR_ASSIGNMENT", String.valueOf(saved.getId()),
                "Thay giám thị " + oldAssign.getProctor().getProctorCode() + " -> " + substitute.getProctorCode()
                        + " tại phòng " + oldAssign.getRoomSession().getRoom().getRoomCode() + " (" + note + ")",
                request);
        return saved;
    }

    private void validateProctorAvailability(Proctor proctor, ExamRoomSession targetSession) {
        if (!proctor.isActive()) {
            throw new IllegalArgumentException("Giám thị " + proctor.getProctorCode() + " đang tạm nghỉ.");
        }
        if (proctorAssignmentRepository.findByRoomSessionIdAndProctorId(targetSession.getId(), proctor.getId())
                .filter(a -> ACTIVE_PROCTOR_STATUSES.contains(a.getCheckinStatus()))
                .isPresent()) {
            throw new IllegalArgumentException("Giám thị " + proctor.getProctorCode() + " đã có mặt trong phòng này.");
        }
        ExamShift targetShift = targetSession.getShift();
        List<ProctorAssignment> pActive = proctorAssignmentRepository
                .findByProctorIdAndCheckinStatusIn(proctor.getId(), ACTIVE_PROCTOR_STATUSES);
        for (ProctorAssignment a : pActive) {
            if (shiftsOverlap(a.getRoomSession().getShift(), targetShift)) {
                throw new IllegalArgumentException("Giám thị " + proctor.getProctorCode()
                        + " bị trùng giờ với ca " + a.getRoomSession().getShift().getShiftCode()
                        + " (phòng " + a.getRoomSession().getRoom().getRoomCode() + ").");
            }
        }
        LocalDate date = targetShift.getExamDate();
        long sameDay = pActive.stream()
                .filter(a -> a.getRoomSession().getShift().getExamDate().equals(date))
                .count();
        if (sameDay >= proctor.getMaxShiftsPerDay()) {
            throw new IllegalArgumentException("Giám thị " + proctor.getProctorCode()
                    + " đã đạt tối đa " + proctor.getMaxShiftsPerDay() + " ca trong ngày " + date + ".");
        }
    }

    private boolean shiftsOverlap(ExamShift s1, ExamShift s2) {
        return s1.getExamDate().equals(s2.getExamDate())
                && s1.getStartTime().isBefore(s2.getEndTime())
                && s2.getStartTime().isBefore(s1.getEndTime());
    }

    private int toMinutes(LocalTime t) {
        return t.getHour() * 60 + t.getMinute();
    }
}
