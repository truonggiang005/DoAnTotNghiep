package com.exam.config;

import com.exam.model.*;
import com.exam.repository.*;
import com.exam.service.ExamDataService;
import com.exam.service.ScheduleService;
import com.exam.service.TicketService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalTime;

@Component
public class DataSeeder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);

    private final UserRepository userRepository;
    private final StudentRepository studentRepository;
    private final ProctorRepository proctorRepository;
    private final ExamRepository examRepository;
    private final ExamDataService examDataService;
    private final TicketService ticketService;
    private final ScheduleService scheduleService;
    private final PasswordEncoder passwordEncoder;
    private final AppProperties appProperties;

    public DataSeeder(UserRepository userRepository,
                      StudentRepository studentRepository,
                      ProctorRepository proctorRepository,
                      ExamRepository examRepository,
                      ExamDataService examDataService,
                      TicketService ticketService,
                      ScheduleService scheduleService,
                      PasswordEncoder passwordEncoder,
                      AppProperties appProperties) {
        this.userRepository = userRepository;
        this.studentRepository = studentRepository;
        this.proctorRepository = proctorRepository;
        this.examRepository = examRepository;
        this.examDataService = examDataService;
        this.ticketService = ticketService;
        this.scheduleService = scheduleService;
        this.passwordEncoder = passwordEncoder;
        this.appProperties = appProperties;
    }

    @Override
    public void run(String... args) {
        if (!appProperties.getSeed().isEnabled()) {
            return;
        }

        if (userRepository.count() == 0) {
            createUser("staff01", "Staff@123", "Nguyễn Văn An", "staff01@exam.local", "0901000001", Role.STAFF);
            createUser("proctor01", "Proctor@123", "Trần Thị Bình", "proctor01@exam.local", "0901000002", Role.PROCTOR);
            createUser("sv001", "Student@123", "Lê Minh Châu", "sv001@exam.local", "0901000003", Role.STUDENT);
            log.info("[SEED] Da khoi tao 3 tai khoan mau: staff01, proctor01, sv001");
        }

        userRepository.findByUsernameIgnoreCase("proctor01").ifPresent(u -> {
            if (proctorRepository.findByUserUsernameIgnoreCase(u.getUsername()).isEmpty()) {
                Proctor p = new Proctor();
                p.setUser(u);
                p.setProctorCode("GV001");
                p.setDepartment("Khoa Công nghệ thông tin");
                p.setMaxShiftsPerDay(2);
                p.setActive(true);
                proctorRepository.save(p);
            }
        });

        userRepository.findByUsernameIgnoreCase("sv001").ifPresent(u -> {
            if (studentRepository.findByUserUsernameIgnoreCase(u.getUsername()).isEmpty()) {
                Student s = new Student();
                s.setUser(u);
                s.setStudentCode("SV001");
                s.setClassName("CNTT01");
                s.setFaculty("Công nghệ thông tin");
                s.setDob(LocalDate.of(2004, 5, 15));
                s.setIdCardNumber("001204000001");
                studentRepository.save(s);
            }
        });

        if (appProperties.getSeed().isDemoExam() && examRepository.count() == 0) {
            seedDemoExam();
        }
    }

    private void seedDemoExam() {
        try {
            User staff = userRepository.findByUsernameIgnoreCase("staff01").orElse(null);
            Proctor proctor = proctorRepository.findByUserUsernameIgnoreCase("proctor01").orElse(null);
            Student student = studentRepository.findByUserUsernameIgnoreCase("sv001").orElse(null);
            if (staff == null || proctor == null || student == null) {
                return;
            }
            LocalDate today = LocalDate.now();
            Exam exam = examDataService.createExam("DEMO-2026", "Kỳ thi Demo Phòng Chống Thi Hộ",
                    "2026-1", today.minusDays(1), today.plusDays(7), staff, null);
            Subject subject = examDataService.createSubject("INT1301", "An toàn thông tin (Demo)",
                    90, staff, null);
            ExamShift shift = examDataService.createShift(exam.getId(), subject.getId(), "CA-DEMO",
                    today, LocalTime.of(0, 1), LocalTime.of(23, 59), 30, 15, staff, null);
            Room room = examDataService.createRoom("P101", "Nhà A1", 40, 2, staff, null);
            ExamRoomSession roomSession = ticketService.ensureRoomSession(shift.getId(), room.getId(), staff, null);
            ExamRegistration reg = examDataService.registerStudent(exam.getId(), subject.getId(),
                    student.getStudentCode(), staff, null);
            ticketService.issueTicket(reg.getId(), roomSession.getId(), "S01", staff, null);
            scheduleService.manualAssignProctor(roomSession.getId(), proctor.getId(),
                    ProctorRoleInRoom.CHIEF, staff, null);
            log.info("[SEED] Da khoi tao ky thi DEMO-2026 (Ca CA-DEMO phong P101) cho sv001 & proctor01.");
        } catch (Exception ex) {
            log.warn("[SEED] Bo qua tao ky thi demo: {}", ex.getMessage());
        }
    }

    private User createUser(String username, String rawPassword, String fullName, String email, String phone, Role role) {
        User user = new User();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(rawPassword));
        user.setFullName(fullName);
        user.setEmail(email);
        user.setPhone(phone);
        user.setRole(role);
        user.setStatus(UserStatus.ACTIVE);
        return userRepository.save(user);
    }
}
