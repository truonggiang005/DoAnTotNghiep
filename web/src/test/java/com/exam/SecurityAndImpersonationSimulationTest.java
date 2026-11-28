package com.exam;

import com.exam.model.*;
import com.exam.repository.*;
import com.exam.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SecurityAndImpersonationSimulationTest {

    @TempDir
    static Path tempFaceDir;

    private static HttpServer mockPythonServer;
    private static final AtomicReference<Double> NEXT_SIMILARITY = new AtomicReference<>(0.78);
    private static final AtomicReference<Double> NEXT_LIVENESS = new AtomicReference<>(0.93);

    @DynamicPropertySource
    static void registerDynamicProps(DynamicPropertyRegistry registry) throws IOException {
        mockPythonServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ObjectMapper mapper = new ObjectMapper();
        double[] fixedVec = new double[128];
        fixedVec[0] = 1.0;

        mockPythonServer.createContext("/face/quality", exchange -> {
            byte[] body = mapper.writeValueAsBytes(Map.of(
                    "face_count", 1, "width", 300, "height", 300, "quality_score", 0.90, "issues", List.of()
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        mockPythonServer.createContext("/face/extract", exchange -> {
            byte[] body = mapper.writeValueAsBytes(Map.of(
                    "face_count", 1, "embedding", fixedVec, "dim", 128,
                    "model_version", "opencv-zoo-sface-2021dec-apache2", "latency_ms", 10
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        mockPythonServer.createContext("/face/verify", exchange -> {
            Map<String, Object> payload = new HashMap<>();
            payload.put("face_count", 1);
            payload.put("similarity", NEXT_SIMILARITY.get());
            payload.put("liveness_score", NEXT_LIVENESS.get());
            payload.put("quality_score", 0.88);
            payload.put("issues", List.of());
            payload.put("model_version", "opencv-zoo-sface-2021dec-apache2");
            payload.put("latency_ms", 12);
            byte[] body = mapper.writeValueAsBytes(payload);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        mockPythonServer.start();

        int port = mockPythonServer.getAddress().getPort();
        registry.add("app.storage.face-dir", () -> tempFaceDir.toAbsolutePath().toString());
        registry.add("app.face.base-url", () -> "http://127.0.0.1:" + port);
        registry.add("app.face-match.require-liveness", () -> "true");
    }

    @AfterAll
    static void stopServer() {
        if (mockPythonServer != null) {
            mockPythonServer.stop(0);
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private StudentRepository studentRepository;
    @Autowired private ExamDataService examDataService;
    @Autowired private FaceProfileService faceProfileService;
    @Autowired private TicketService ticketService;
    @Autowired private ScheduleService scheduleService;
    @Autowired private ScanStationService scanStationService;
    @Autowired private ExamTicketRepository examTicketRepository;
    @Autowired private IncidentRepository incidentRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private NotificationService notificationService;

    @Test
    void impersonationAttackScenariosAndSecurityControlsAreEnforced() throws Exception {
        User staff = userRepository.findByUsernameIgnoreCase("staff01").orElseThrow();
        Proctor proctorA = examDataService.createProctor("GV_SEC1", "Giám thị Phòng 1",
                "gv_sec1@exam.local", "0908111222", "CNTT", 4, staff, null);
        Proctor proctorB = examDataService.createProctor("GV_SEC2", "Giám thị Phòng 2",
                "gv_sec2@exam.local", "0908111333", "CNTT", 4, staff, null);
        byte[] sampleJpg = createSampleJpeg(300, 300);

        Student sv1 = ensureApprovedStudent("SV_SEC1", "sv_sec1@exam.local", staff, sampleJpg);
        Student sv2 = ensureApprovedStudent("SV_SEC2", "sv_sec2@exam.local", staff, sampleJpg);
        Student sv3 = ensureApprovedStudent("SV_SEC3", "sv_sec3@exam.local", staff, sampleJpg);

        LocalDate today = LocalDate.now();
        LocalTime nowStart = LocalTime.now().minusMinutes(10);
        LocalTime nowEnd = LocalTime.now().plusMinutes(90);
        if (nowEnd.isBefore(nowStart)) {
            nowStart = LocalTime.of(0, 1);
            nowEnd = LocalTime.of(23, 58);
        }

        Exam exam = examDataService.createExam("SEC-2026", "Kỳ thi Bảo mật B12", "2026-1",
                today.minusDays(1), today.plusDays(1), staff, null);
        Subject subject = examDataService.createSubject("SEC101", "An toàn thi cử", 90, staff, null);
        ExamShift shift = examDataService.createShift(exam.getId(), subject.getId(), "SEC-CA1",
                today, nowStart, nowEnd, 30, 15, staff, null);
        Room roomA = examDataService.createRoom("SEC-P301", "Nhà C", 40, 2, staff, null);
        Room roomB = examDataService.createRoom("SEC-P302", "Nhà C", 40, 2, staff, null);
        ExamRoomSession sessionA = ticketService.ensureRoomSession(shift.getId(), roomA.getId(), staff, null);
        ExamRoomSession sessionB = ticketService.ensureRoomSession(shift.getId(), roomB.getId(), staff, null);

        ExamTicket t1 = issueTicketFor(exam, subject, sv1, sessionA, "S01", staff);
        ExamTicket t2 = issueTicketFor(exam, subject, sv2, sessionA, "S02", staff);
        ExamTicket t3 = issueTicketFor(exam, subject, sv3, sessionA, "S03", staff);

        scheduleService.manualAssignProctor(sessionA.getId(), proctorA.getId(), ProctorRoleInRoom.CHIEF, staff, null);
        scheduleService.manualAssignProctor(sessionB.getId(), proctorB.getId(), ProctorRoleInRoom.CHIEF, staff, null);

        scanStationService.proctorCheckIn(sessionA.getId(), proctorA, null);
        scanStationService.updateStationStatus(sessionA.getId(), proctorA, StationStatus.OPEN, null);
        scanStationService.proctorCheckIn(sessionB.getId(), proctorB, null);
        scanStationService.updateStationStatus(sessionB.getId(), proctorB, StationStatus.OPEN, null);

        // Kịch bản 1: Kẻ thi hộ quét đúng QR của SV_SEC1 nhưng mặt không khớp -> RED + Giám thị REJECT
        String qr1 = ticketService.buildQrPayload(t1);
        ScanStationService.QrScanResponse open1 = scanStationService.openScanSessionFromQr(
                sessionA.getId(), proctorA, qr1, "DEV-A", LocalDateTime.of(today, nowStart.plusMinutes(2)), null);
        assertThat(open1.ok()).isTrue();
        NEXT_SIMILARITY.set(0.19);
        NEXT_LIVENESS.set(0.92);
        ScanStationService.FaceVerifyResponse imposterRes = scanStationService.verifyFaceInSession(
                sessionA.getId(), proctorA, open1.sessionToken(), "DEV-A", sampleJpg, "imposter.jpg", null);
        assertThat(imposterRes.decision()).isEqualTo("RED");
        assertThat(imposterRes.reasonCode()).isEqualTo("LOW_SIMILARITY");
        assertThat(examTicketRepository.findById(t1.getId()).orElseThrow().getStatus()).isEqualTo(TicketStatus.FLAGGED_RED);

        mockMvc.perform(post("/api/station/red-resolve")
                        .with(user("gv_sec1").roles("PROCTOR"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomSessionId\":" + sessionA.getId() + ",\"ticketId\":" + t1.getId()
                                + ",\"action\":\"REJECT\",\"method\":\"MANUAL_OVERRIDE\",\"reason\":\"Người khác đi thi hộ SV_SEC1\"}"))
                .andExpect(status().isOk());
        assertThat(examTicketRepository.findById(t1.getId()).orElseThrow().getStatus())
                .isEqualTo(TicketStatus.MANUAL_REJECTED);

        // Kịch bản 2: Ảnh in / Video giả mạo (similarity cao 0.92 nhưng liveness thấp 0.14) -> SPOOF_SUSPECTED -> RED
        String qr2 = ticketService.buildQrPayload(t2);
        ScanStationService.QrScanResponse open2 = scanStationService.openScanSessionFromQr(
                sessionA.getId(), proctorA, qr2, "DEV-A", LocalDateTime.of(today, nowStart.plusMinutes(3)), null);
        NEXT_SIMILARITY.set(0.92);
        NEXT_LIVENESS.set(0.14);
        ScanStationService.FaceVerifyResponse spoofRes = scanStationService.verifyFaceInSession(
                sessionA.getId(), proctorA, open2.sessionToken(), "DEV-A", sampleJpg, "print_attack.jpg", null);
        assertThat(spoofRes.decision()).isEqualTo("RED");
        assertThat(spoofRes.reasonCode()).isEqualTo("SPOOF_SUSPECTED");
        assertThat(incidentRepository.findByRoomSessionIdOrderByCreatedAtDesc(sessionA.getId()))
                .anyMatch(i -> i.getIncidentType() == IncidentType.SPOOF_ATTEMPT);

        // Chính sách fail-closed khi require-liveness=true mà không có điểm liveness -> ERROR
        NEXT_LIVENESS.set(null);
        ScanStationService.QrScanResponse open3FailClosed = scanStationService.openScanSessionFromQr(
                sessionA.getId(), proctorA, ticketService.buildQrPayload(t3), "DEV-A",
                LocalDateTime.of(today, nowStart.plusMinutes(4)), null);
        assertThat(open3FailClosed.ok()).isTrue();
        ScanStationService.FaceVerifyResponse failClosedRes = scanStationService.verifyFaceInSession(
                sessionA.getId(), proctorA, open3FailClosed.sessionToken(), "DEV-A", sampleJpg, "live.jpg", null);
        assertThat(failClosedRes.decision()).isEqualTo("ERROR");
        assertThat(failClosedRes.reasonCode()).isEqualTo("LIVENESS_MODEL_NOT_READY");

        // Kịch bản 3: Giả mạo chữ ký QR, quét nhầm phòng, thiết bị song song và gửi ảnh không có phiên QR
        String tamperedQr = qr2.substring(0, qr2.length() - 1) + (qr2.endsWith("0") ? "1" : "0");
        assertThat(scanStationService.openScanSessionFromQr(
                sessionA.getId(), proctorA, tamperedQr, "DEV-A", LocalDateTime.of(today, nowStart.plusMinutes(5)), null)
                .reasonCode()).isEqualTo("INVALID_SIGNATURE");

        assertThat(scanStationService.openScanSessionFromQr(
                sessionB.getId(), proctorB, ticketService.buildQrPayload(t3), "DEV-B",
                LocalDateTime.of(today, nowStart.plusMinutes(5)), null).reasonCode())
                .isEqualTo("WRONG_ROOM");

        // Mở phiên hợp lệ cho SV_SEC3 trên DEV-A, kiểm tra DEV-B bị từ chối CONCURRENT_DEVICE_CONFLICT
        ScanStationService.QrScanResponse open3DevA = scanStationService.openScanSessionFromQr(
                sessionA.getId(), proctorA, ticketService.buildQrPayload(t3), "DEV-A",
                LocalDateTime.of(today, nowStart.plusMinutes(6)), null);
        assertThat(open3DevA.ok()).isTrue();
        ScanStationService.QrScanResponse devBConflict = scanStationService.openScanSessionFromQr(
                sessionA.getId(), proctorA, ticketService.buildQrPayload(t3), "DEV-B",
                LocalDateTime.of(today, nowStart.plusMinutes(6)), null);
        assertThat(devBConflict.ok()).isFalse();
        assertThat(devBConflict.reasonCode()).isEqualTo("CONCURRENT_DEVICE_CONFLICT");

        // Gửi ảnh không có sessionToken hoặc sessionToken giả -> 403
        mockMvc.perform(multipart("/api/station/face-verify")
                        .file(new MockMultipartFile("file", "bypass_empty.jpg", "image/jpeg", sampleJpg))
                        .param("roomSessionId", String.valueOf(sessionA.getId()))
                        .with(user("gv_sec1").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(multipart("/api/station/face-verify")
                        .file(new MockMultipartFile("file", "bypass.jpg", "image/jpeg", sampleJpg))
                        .param("roomSessionId", String.valueOf(sessionA.getId()))
                        .param("sessionToken", "FORGED-TOKEN")
                        .with(user("gv_sec1").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().isForbidden());

        // SV_SEC3 điểm danh Xanh -> sau đó tráo người giữa ca bị quét lại không QR phát hiện CRITICAL
        NEXT_SIMILARITY.set(0.80);
        NEXT_LIVENESS.set(0.95);
        ScanStationService.FaceVerifyResponse ok3 = scanStationService.verifyFaceInSession(
                sessionA.getId(), proctorA, open3DevA.sessionToken(), "DEV-A", sampleJpg, "live3.jpg", null);
        assertThat(ok3.decision()).isEqualTo("GREEN");

        mockMvc.perform(post("/proctor/sessions/" + sessionA.getId() + "/recheck/random")
                        .param("count", "1")
                        .with(user("gv_sec1").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());
        NEXT_SIMILARITY.set(0.22);
        mockMvc.perform(multipart("/api/station/recheck-verify")
                        .file(new MockMultipartFile("file", "swap_mid.jpg", "image/jpeg", sampleJpg))
                        .param("roomSessionId", String.valueOf(sessionA.getId()))
                        .param("taskId", String.valueOf(extractLatestRecheckId(sessionA.getId())))
                        .with(user("gv_sec1").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED_RED"));

        assertThat(notificationService.listForUser(staff.getId()))
                .extracting(Notification::getTitle)
                .anyMatch(t -> t.contains("Từ chối thí sinh ca Đỏ"))
                .anyMatch(t -> t.contains("Cảnh báo giả mạo"))
                .anyMatch(t -> t.contains("NGHI THI HỘ"));

        // Kịch bản 4: Kiểm tra HTTP Security Headers, CSRF, RBAC chéo phòng, OTP Gate & Khóa brute-force
        mockMvc.perform(get("/login"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().exists("Permissions-Policy"))
                .andExpect(header().string("Content-Security-Policy", containsString("default-src 'self'")));

        // Thiếu CSRF bị 403
        mockMvc.perform(post("/api/station/red-resolve")
                        .with(user("gv_sec1").roles("PROCTOR"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());

        // Giám thị phòng B truy cập trái phép phòng A hoặc đọc ảnh thí sinh phòng A -> chặn; Khảo thí bị chặn trạm quét; Giám thị bị chặn báo cáo staff
        mockMvc.perform(get("/proctor/sessions/" + sessionA.getId() + "/tickets/" + t1.getId() + "/student-photo")
                        .with(user("gv_sec2").roles("PROCTOR")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/proctor/sessions/" + sessionA.getId() + "/tickets/" + t1.getId() + "/student-photo")
                        .with(user("gv_sec1").roles("PROCTOR")))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")));
        mockMvc.perform(get("/staff/monitor").with(user("gv_sec1").roles("PROCTOR")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/staff/reports/export.csv").with(user("sv_sec1").roles("STUDENT")))
                .andExpect(status().isForbidden());

        // Cổng ROLE_PRE_OTP: đăng nhập đúng mật khẩu nhưng chưa nhập OTP -> không được vào trang bảo vệ
        MvcResult preOtpLogin = mockMvc.perform(post("/login")
                        .param("username", "gv_sec1")
                        .param("password", "Proctor@123")
                        .with(csrf()))
                .andExpect(redirectedUrl("/otp-verify"))
                .andReturn();
        MockHttpSession preOtpSession = (MockHttpSession) preOtpLogin.getRequest().getSession(false);
        mockMvc.perform(get("/proctor/sessions").session(preOtpSession))
                .andExpect(redirectedUrl("/otp-verify"));
        mockMvc.perform(get("/notifications").session(preOtpSession))
                .andExpect(redirectedUrl("/otp-verify"));

        // Khóa tài khoản khi nhập sai mật khẩu quá 3 lần
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/login")
                            .param("username", "sv_sec2")
                            .param("password", "WrongPass!1")
                            .with(csrf()))
                    .andExpect(status().is3xxRedirection());
        }
        assertThat(userRepository.findByUsernameIgnoreCase("sv_sec2").orElseThrow().getStatus())
                .isEqualTo(UserStatus.LOCKED);
        mockMvc.perform(post("/login")
                        .param("username", "sv_sec2")
                        .param("password", "Student@123")
                        .with(csrf()))
                .andExpect(redirectedUrl("/login?locked"));

        // Kịch bản 5: Xác nhận ảnh khuôn mặt trên đĩa được mã hóa AES-256-GCM và xóa vật lý khi thu hồi đồng ý
        FaceProfile profile1 = faceProfileService.getActiveApprovedProfile(sv1.getId()).orElseThrow();
        Path encPath = Path.of(profile1.getPhotoEncryptedPath());
        assertThat(Files.exists(encPath)).isTrue();
        byte[] cipherBytes = Files.readAllBytes(encPath);
        assertThat(cipherBytes.length).isGreaterThan(sampleJpg.length);
        assertThat(cipherBytes[0] == (byte) 0xFF && cipherBytes[1] == (byte) 0xD8).isFalse();

        faceProfileService.revokeConsent(sv1, null);
        assertThat(Files.exists(encPath)).isFalse();
        assertThat(faceProfileService.getActiveApprovedProfile(sv1.getId())).isEmpty();

        assertThat(auditLogRepository.findAll().stream().map(AuditLog::getAction).toList())
                .contains("RED_CASE_MANUAL_REJECTED", "FACE_REJECTED_NO_SESSION",
                        "CONCURRENT_TICKET_DETECTED", "RECHECK_FAILED_RED",
                        "ACCESS_DENIED", "ACCOUNT_LOCKED", "FACE_CONSENT_REVOKED");
    }

    @Autowired private RecheckTaskRepository recheckTaskRepository;

    private Long extractLatestRecheckId(Long roomSessionId) {
        return recheckTaskRepository.findByRoomSessionIdOrderBySelectedAtDesc(roomSessionId).get(0).getId();
    }

    private Student ensureApprovedStudent(String code, String email, User staff, byte[] sampleJpg) {
        Student student = studentRepository.findByStudentCodeIgnoreCase(code).orElseGet(() ->
                examDataService.createStudent(code, "Sinh viên " + code, email,
                        "0907000000", "D22", "CNTT", LocalDate.of(2004, 1, 1), "001204008899", staff, null));
        if (faceProfileService.getActiveApprovedProfile(student.getId()).isEmpty()) {
            faceProfileService.grantConsent(student, 180, null);
            FaceProfile p = faceProfileService.uploadStudentPhoto(student,
                    new MockMultipartFile("file", code + ".jpg", "image/jpeg", sampleJpg), null);
            faceProfileService.approveProfile(p.getId(), staff, null);
        }
        return student;
    }

    private ExamTicket issueTicketFor(Exam exam, Subject subject, Student student,
                                      ExamRoomSession session, String seat, User staff) {
        ExamRegistration reg = examDataService.registerStudent(exam.getId(), subject.getId(),
                student.getStudentCode(), staff, null);
        return ticketService.issueTicket(reg.getId(), session.getId(), seat, staff, null);
    }

    private byte[] createSampleJpeg(int width, int height) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.LIGHT_GRAY);
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }
}
