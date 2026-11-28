package com.exam.service;

import com.exam.config.AppProperties;
import com.exam.model.*;
import com.exam.repository.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

@Service
public class ExamDataService {

    public record DashboardCounts(long exams, long subjects, long rooms, long students, long proctors) {
    }

    private final ExamRepository examRepository;
    private final SubjectRepository subjectRepository;
    private final RoomRepository roomRepository;
    private final ExamShiftRepository examShiftRepository;
    private final ExamRegistrationRepository examRegistrationRepository;
    private final StudentRepository studentRepository;
    private final ProctorRepository proctorRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditLogService auditLogService;
    private final AppProperties appProperties;

    public ExamDataService(ExamRepository examRepository,
                           SubjectRepository subjectRepository,
                           RoomRepository roomRepository,
                           ExamShiftRepository examShiftRepository,
                           ExamRegistrationRepository examRegistrationRepository,
                           StudentRepository studentRepository,
                           ProctorRepository proctorRepository,
                           UserRepository userRepository,
                           PasswordEncoder passwordEncoder,
                           AuditLogService auditLogService,
                           AppProperties appProperties) {
        this.examRepository = examRepository;
        this.subjectRepository = subjectRepository;
        this.roomRepository = roomRepository;
        this.examShiftRepository = examShiftRepository;
        this.examRegistrationRepository = examRegistrationRepository;
        this.studentRepository = studentRepository;
        this.proctorRepository = proctorRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditLogService = auditLogService;
        this.appProperties = appProperties;
    }

    @Transactional(readOnly = true)
    public DashboardCounts getDashboardCounts() {
        return new DashboardCounts(
                examRepository.count(),
                subjectRepository.count(),
                roomRepository.count(),
                studentRepository.count(),
                proctorRepository.count()
        );
    }

    // --- KỲ THI ---

    @Transactional(readOnly = true)
    public List<Exam> listExams() {
        return examRepository.findAllByOrderByStartDateDescIdDesc();
    }

    @Transactional(readOnly = true)
    public Exam getExamOrThrow(Long id) {
        return examRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy kỳ thi #" + id));
    }

    @Transactional
    public Exam createExam(String rawCode, String rawName, String semester,
                           LocalDate startDate, LocalDate endDate,
                           User actor, HttpServletRequest request) {
        String code = requireText(rawCode, "Mã kỳ thi").toUpperCase();
        String name = requireText(rawName, "Tên kỳ thi");
        if (startDate == null || endDate == null || endDate.isBefore(startDate)) {
            throw new IllegalArgumentException("Ngày kết thúc phải lớn hơn hoặc bằng ngày bắt đầu.");
        }
        if (examRepository.existsByExamCodeIgnoreCase(code)) {
            throw new IllegalArgumentException("Mã kỳ thi đã tồn tại: " + code);
        }

        Exam exam = new Exam();
        exam.setExamCode(code);
        exam.setName(name);
        exam.setSemester(trimToNull(semester));
        exam.setStartDate(startDate);
        exam.setEndDate(endDate);
        exam.setStatus(ExamStatus.DRAFT);
        exam.setCreatedBy(actor);
        Exam saved = examRepository.save(exam);

        auditLogService.record(actor, actor.getUsername(), "CREATE_EXAM", "EXAM",
                String.valueOf(saved.getId()), "Tạo kỳ thi " + code + " - " + name, request);
        return saved;
    }

    @Transactional
    public void updateExamStatus(Long examId, ExamStatus status, User actor, HttpServletRequest request) {
        Exam exam = getExamOrThrow(examId);
        ExamStatus oldStatus = exam.getStatus();
        exam.setStatus(status);
        examRepository.save(exam);
        auditLogService.record(actor, actor.getUsername(), "UPDATE_EXAM_STATUS", "EXAM",
                String.valueOf(exam.getId()),
                "Đổi trạng thái kỳ thi " + exam.getExamCode() + ": " + oldStatus + " -> " + status, request);
    }

    @Transactional
    public void deleteExam(Long examId, User actor, HttpServletRequest request) {
        Exam exam = getExamOrThrow(examId);
        if (examShiftRepository.countByExamId(examId) > 0 || examRegistrationRepository.countByExamId(examId) > 0) {
            throw new IllegalArgumentException("Không thể xóa kỳ thi đã có ca thi hoặc sinh viên đăng ký.");
        }
        examRepository.delete(exam);
        auditLogService.record(actor, actor.getUsername(), "DELETE_EXAM", "EXAM",
                String.valueOf(examId), "Xóa kỳ thi " + exam.getExamCode(), request);
    }

    // --- MÔN THI ---

    @Transactional(readOnly = true)
    public List<Subject> listSubjects() {
        return subjectRepository.findAllByOrderBySubjectCodeAsc();
    }

    @Transactional
    public Subject createSubject(String rawCode, String rawName, int durationMinutes,
                                 User actor, HttpServletRequest request) {
        String code = requireText(rawCode, "Mã môn thi").toUpperCase();
        String name = requireText(rawName, "Tên môn thi");
        if (durationMinutes <= 0) {
            throw new IllegalArgumentException("Thời lượng thi phải lớn hơn 0 phút.");
        }
        if (subjectRepository.existsBySubjectCodeIgnoreCase(code)) {
            throw new IllegalArgumentException("Mã môn thi đã tồn tại: " + code);
        }

        Subject subject = new Subject();
        subject.setSubjectCode(code);
        subject.setName(name);
        subject.setDurationMinutes(durationMinutes);
        Subject saved = subjectRepository.save(subject);

        auditLogService.record(actor, actor.getUsername(), "CREATE_SUBJECT", "SUBJECT",
                String.valueOf(saved.getId()), "Tạo môn thi " + code + " - " + name, request);
        return saved;
    }

    @Transactional
    public void deleteSubject(Long subjectId, User actor, HttpServletRequest request) {
        Subject subject = subjectRepository.findById(subjectId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy môn thi #" + subjectId));
        if (examShiftRepository.countBySubjectId(subjectId) > 0 || examRegistrationRepository.countBySubjectId(subjectId) > 0) {
            throw new IllegalArgumentException("Không thể xóa môn thi đang được sử dụng trong ca thi hoặc đăng ký.");
        }
        subjectRepository.delete(subject);
        auditLogService.record(actor, actor.getUsername(), "DELETE_SUBJECT", "SUBJECT",
                String.valueOf(subjectId), "Xóa môn thi " + subject.getSubjectCode(), request);
    }

    // --- CA THI ---

    @Transactional(readOnly = true)
    public List<ExamShift> listShifts(Long examId) {
        return examShiftRepository.findByExamIdOrderByExamDateAscStartTimeAsc(examId);
    }

    @Transactional
    public ExamShift createShift(Long examId, Long subjectId, String rawShiftCode,
                                 LocalDate examDate, LocalTime startTime, LocalTime endTime,
                                 int openBeforeMinutes, int closeAfterMinutes,
                                 User actor, HttpServletRequest request) {
        Exam exam = getExamOrThrow(examId);
        Subject subject = subjectRepository.findById(subjectId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy môn thi #" + subjectId));
        String shiftCode = requireText(rawShiftCode, "Mã ca thi").toUpperCase();

        if (examDate == null || examDate.isBefore(exam.getStartDate()) || examDate.isAfter(exam.getEndDate())) {
            throw new IllegalArgumentException("Ngày thi của ca phải nằm trong thời gian kỳ thi ("
                    + exam.getStartDate() + " đến " + exam.getEndDate() + ").");
        }
        if (startTime == null || endTime == null || !endTime.isAfter(startTime)) {
            throw new IllegalArgumentException("Giờ kết thúc phải sau giờ bắt đầu.");
        }
        if (openBeforeMinutes < 0 || closeAfterMinutes < 0) {
            throw new IllegalArgumentException("Thời gian mở/đóng check-in không được âm.");
        }
        if (examShiftRepository.existsByExamIdAndShiftCodeIgnoreCase(examId, shiftCode)) {
            throw new IllegalArgumentException("Mã ca '" + shiftCode + "' đã tồn tại trong kỳ thi này.");
        }

        ExamShift shift = new ExamShift();
        shift.setExam(exam);
        shift.setSubject(subject);
        shift.setShiftCode(shiftCode);
        shift.setExamDate(examDate);
        shift.setStartTime(startTime);
        shift.setEndTime(endTime);
        shift.setCheckinOpenMinutesBefore(openBeforeMinutes);
        shift.setCheckinCloseMinutesAfter(closeAfterMinutes);
        shift.setStatus(ShiftStatus.SCHEDULED);
        ExamShift saved = examShiftRepository.save(shift);

        auditLogService.record(actor, actor.getUsername(), "CREATE_SHIFT", "EXAM_SHIFT",
                String.valueOf(saved.getId()),
                "Tạo ca " + shiftCode + " môn " + subject.getSubjectCode() + " ngày " + examDate, request);
        return saved;
    }

    @Transactional
    public void deleteShift(Long shiftId, User actor, HttpServletRequest request) {
        ExamShift shift = examShiftRepository.findById(shiftId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy ca thi #" + shiftId));
        examShiftRepository.delete(shift);
        auditLogService.record(actor, actor.getUsername(), "DELETE_SHIFT", "EXAM_SHIFT",
                String.valueOf(shiftId), "Xóa ca thi " + shift.getShiftCode(), request);
    }

    // --- ĐĂNG KÝ THI ---

    @Transactional(readOnly = true)
    public List<ExamRegistration> listRegistrations(Long examId) {
        return examRegistrationRepository.findByExamIdOrderBySubjectSubjectCodeAscStudentStudentCodeAsc(examId);
    }

    @Transactional
    public ExamRegistration registerStudent(Long examId, Long subjectId, String rawStudentCode,
                                            User actor, HttpServletRequest request) {
        Exam exam = getExamOrThrow(examId);
        Subject subject = subjectRepository.findById(subjectId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy môn thi #" + subjectId));
        String studentCode = requireText(rawStudentCode, "Mã sinh viên").toUpperCase();
        Student student = studentRepository.findByStudentCodeIgnoreCase(studentCode)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy sinh viên mã: " + studentCode));
        return registerStudentInternal(exam, subject, student, actor, request);
    }

    @Transactional
    public ExamRegistration registerStudentByCodes(String rawExamCode, String rawSubjectCode, String rawStudentCode,
                                                   User actor, HttpServletRequest request) {
        String examCode = requireText(rawExamCode, "Mã kỳ thi").toUpperCase();
        String subjectCode = requireText(rawSubjectCode, "Mã môn thi").toUpperCase();
        String studentCode = requireText(rawStudentCode, "Mã sinh viên").toUpperCase();

        Exam exam = examRepository.findByExamCodeIgnoreCase(examCode)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy kỳ thi mã: " + examCode));
        Subject subject = subjectRepository.findBySubjectCodeIgnoreCase(subjectCode)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy môn thi mã: " + subjectCode));
        Student student = studentRepository.findByStudentCodeIgnoreCase(studentCode)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy sinh viên mã: " + studentCode));
        return registerStudentInternal(exam, subject, student, actor, request);
    }

    private ExamRegistration registerStudentInternal(Exam exam, Subject subject, Student student,
                                                     User actor, HttpServletRequest request) {
        if (examRegistrationRepository.existsByExamIdAndSubjectIdAndStudentId(exam.getId(), subject.getId(), student.getId())) {
            throw new IllegalArgumentException("Sinh viên " + student.getStudentCode()
                    + " đã đăng ký môn " + subject.getSubjectCode() + " trong kỳ thi " + exam.getExamCode());
        }
        ExamRegistration reg = new ExamRegistration();
        reg.setExam(exam);
        reg.setSubject(subject);
        reg.setStudent(student);
        reg.setStatus(RegistrationStatus.REGISTERED);
        ExamRegistration saved = examRegistrationRepository.save(reg);

        auditLogService.record(actor, actor.getUsername(), "CREATE_REGISTRATION", "EXAM_REGISTRATION",
                String.valueOf(saved.getId()),
                "Đăng ký " + student.getStudentCode() + " thi " + subject.getSubjectCode() + " (" + exam.getExamCode() + ")",
                request);
        return saved;
    }

    @Transactional
    public void deleteRegistration(Long regId, User actor, HttpServletRequest request) {
        ExamRegistration reg = examRegistrationRepository.findById(regId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy đăng ký #" + regId));
        examRegistrationRepository.delete(reg);
        auditLogService.record(actor, actor.getUsername(), "DELETE_REGISTRATION", "EXAM_REGISTRATION",
                String.valueOf(regId), "Hủy đăng ký " + reg.getStudent().getStudentCode(), request);
    }

    // --- PHÒNG THI ---

    @Transactional(readOnly = true)
    public List<Room> listRooms() {
        return roomRepository.findAllByOrderByRoomCodeAsc();
    }

    @Transactional
    public Room createRoom(String rawCode, String building, int capacity, int requiredProctors,
                           User actor, HttpServletRequest request) {
        String code = requireText(rawCode, "Mã phòng").toUpperCase();
        if (capacity <= 0) {
            throw new IllegalArgumentException("Sức chứa phòng phải lớn hơn 0.");
        }
        if (requiredProctors <= 0) {
            throw new IllegalArgumentException("Số giám thị tối thiểu phải >= 1.");
        }
        if (roomRepository.existsByRoomCodeIgnoreCase(code)) {
            throw new IllegalArgumentException("Mã phòng đã tồn tại: " + code);
        }

        Room room = new Room();
        room.setRoomCode(code);
        room.setBuilding(trimToNull(building));
        room.setCapacity(capacity);
        room.setRequiredProctors(requiredProctors);
        room.setActive(true);
        Room saved = roomRepository.save(room);

        auditLogService.record(actor, actor.getUsername(), "CREATE_ROOM", "ROOM",
                String.valueOf(saved.getId()), "Tạo phòng " + code + " (sức chứa " + capacity + ")", request);
        return saved;
    }

    @Transactional
    public void toggleRoomActive(Long roomId, User actor, HttpServletRequest request) {
        Room room = roomRepository.findById(roomId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy phòng #" + roomId));
        room.setActive(!room.isActive());
        roomRepository.save(room);
        auditLogService.record(actor, actor.getUsername(), "TOGGLE_ROOM", "ROOM",
                String.valueOf(roomId), "Phòng " + room.getRoomCode() + " active=" + room.isActive(), request);
    }

    // --- SINH VIÊN ---

    @Transactional(readOnly = true)
    public List<Student> searchStudents(String keyword) {
        return studentRepository.search(keyword == null ? "" : keyword.trim());
    }

    @Transactional
    public Student createStudent(String rawCode, String rawFullName, String rawEmail, String phone,
                                 String className, String faculty, LocalDate dob, String idCardNumber,
                                 User actor, HttpServletRequest request) {
        String code = requireText(rawCode, "Mã sinh viên").toUpperCase();
        String fullName = requireText(rawFullName, "Họ tên sinh viên");
        String email = requireText(rawEmail, "Email sinh viên").toLowerCase();

        if (studentRepository.existsByStudentCodeIgnoreCase(code)) {
            throw new IllegalArgumentException("Mã sinh viên đã tồn tại: " + code);
        }

        User user = createAccountUser(code.toLowerCase(), appProperties.getSeed().getDefaultStudentPassword(),
                fullName, email, phone, Role.STUDENT);

        Student student = new Student();
        student.setUser(user);
        student.setStudentCode(code);
        student.setClassName(trimToNull(className));
        student.setFaculty(trimToNull(faculty));
        student.setDob(dob);
        student.setIdCardNumber(trimToNull(idCardNumber));
        Student saved = studentRepository.save(student);

        auditLogService.record(actor, actor.getUsername(), "CREATE_STUDENT", "STUDENT",
                String.valueOf(saved.getId()), "Thêm sinh viên " + code + " - " + fullName, request);
        return saved;
    }

    @Transactional
    public void toggleStudentNoFaceBypass(Long studentId, User actor, HttpServletRequest request) {
        Student student = studentRepository.findById(studentId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy sinh viên #" + studentId));
        student.setNoFaceBypassAllowed(!student.isNoFaceBypassAllowed());
        studentRepository.save(student);
        auditLogService.record(actor, actor.getUsername(), "TOGGLE_NO_FACE_BYPASS", "STUDENT",
                String.valueOf(studentId),
                "Sinh viên " + student.getStudentCode() + " noFaceBypass=" + student.isNoFaceBypassAllowed(), request);
    }

    // --- GIÁM THỊ ---

    @Transactional(readOnly = true)
    public List<Proctor> searchProctors(String keyword) {
        return proctorRepository.search(keyword == null ? "" : keyword.trim());
    }

    @Transactional
    public Proctor createProctor(String rawCode, String rawFullName, String rawEmail, String phone,
                                 String department, int maxShiftsPerDay,
                                 User actor, HttpServletRequest request) {
        String code = requireText(rawCode, "Mã giám thị").toUpperCase();
        String fullName = requireText(rawFullName, "Họ tên giám thị");
        String email = requireText(rawEmail, "Email giám thị").toLowerCase();
        if (maxShiftsPerDay <= 0) {
            throw new IllegalArgumentException("Số ca tối đa/ngày phải >= 1.");
        }
        if (proctorRepository.existsByProctorCodeIgnoreCase(code)) {
            throw new IllegalArgumentException("Mã giám thị đã tồn tại: " + code);
        }

        User user = createAccountUser(code.toLowerCase(), appProperties.getSeed().getDefaultProctorPassword(),
                fullName, email, phone, Role.PROCTOR);

        Proctor proctor = new Proctor();
        proctor.setUser(user);
        proctor.setProctorCode(code);
        proctor.setDepartment(trimToNull(department));
        proctor.setMaxShiftsPerDay(maxShiftsPerDay);
        proctor.setActive(true);
        Proctor saved = proctorRepository.save(proctor);

        auditLogService.record(actor, actor.getUsername(), "CREATE_PROCTOR", "PROCTOR",
                String.valueOf(saved.getId()), "Thêm giám thị " + code + " - " + fullName, request);
        return saved;
    }

    @Transactional
    public void toggleProctorActive(Long proctorId, User actor, HttpServletRequest request) {
        Proctor proctor = proctorRepository.findById(proctorId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy giám thị #" + proctorId));
        proctor.setActive(!proctor.isActive());
        proctorRepository.save(proctor);
        auditLogService.record(actor, actor.getUsername(), "TOGGLE_PROCTOR", "PROCTOR",
                String.valueOf(proctorId), "Giám thị " + proctor.getProctorCode() + " active=" + proctor.isActive(), request);
    }

    // --- HELPERS DÙNG CHUNG ---

    private User createAccountUser(String username, String rawPassword, String fullName,
                                   String email, String phone, Role role) {
        if (userRepository.existsByUsernameIgnoreCase(username)) {
            throw new IllegalArgumentException("Tên đăng nhập đã tồn tại: " + username);
        }
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw new IllegalArgumentException("Email đã tồn tại: " + email);
        }
        User user = new User();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        user.setFullName(fullName);
        user.setEmail(email);
        user.setPhone(trimToNull(phone));
        user.setRole(role);
        user.setStatus(UserStatus.ACTIVE);
        return userRepository.save(user);
    }

    private String requireText(String value, String fieldLabel) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldLabel + " không được để trống.");
        }
        return value.trim();
    }

    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
