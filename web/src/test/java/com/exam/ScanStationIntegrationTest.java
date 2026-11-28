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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ScanStationIntegrationTest {

    @TempDir
    static Path tempFaceDir;

    private static HttpServer mockPythonServer;
    private static final AtomicReference<Double> NEXT_SIMILARITY = new AtomicReference<>(0.72);
    private static final AtomicReference<Double> NEXT_LIVENESS = new AtomicReference<>(0.92);
    private static final AtomicInteger NEXT_FACE_COUNT = new AtomicInteger(1);

    @DynamicPropertySource
    static void registerDynamicProps(DynamicPropertyRegistry registry) throws IOException {
        mockPythonServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ObjectMapper mapper = new ObjectMapper();
        double[] fixedVec = new double[128];
        fixedVec[0] = 1.0;

        mockPythonServer.createContext("/face/quality", exchange -> {
            byte[] body = mapper.writeValueAsBytes(Map.of(
                    "face_count", 1, "width", 300, "height", 300, "quality_score", 0.88, "issues", List.of()
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        mockPythonServer.createContext("/face/extract", exchange -> {
            byte[] body = mapper.writeValueAsBytes(Map.of(
                    "face_count", 1, "embedding", fixedVec, "dim", 128,
                    "model_version", "opencv-zoo-sface-2021dec-apache2", "latency_ms", 11
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        mockPythonServer.createContext("/face/verify", exchange -> {
            int fc = NEXT_FACE_COUNT.get();
            Map<String, Object> payload = fc == 1
                    ? Map.of("face_count", 1, "similarity", NEXT_SIMILARITY.get(),
                    "liveness_score", NEXT_LIVENESS.get(),
                    "quality_score", 0.85, "issues", List.of(),
                    "model_version", "opencv-zoo-sface-2021dec-apache2", "latency_ms", 14)
                    : Map.of("face_count", fc, "quality_score", 0.1,
                    "issues", List.of("NO_FACE_DETECTED"),
                    "model_version", "opencv-zoo-sface-2021dec-apache2", "latency_ms", 9);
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
    }

    @AfterAll
    static void stopServer() {
        if (mockPythonServer != null) {
            mockPythonServer.stop(0);
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private StudentRepository studentRepository;
    @Autowired private ProctorRepository proctorRepository;
    @Autowired private ExamDataService examDataService;
    @Autowired private FaceProfileService faceProfileService;
    @Autowired private TicketService ticketService;
    @Autowired private ScanStationService scanStationService;
    @Autowired private ExamTicketRepository examTicketRepository;
    @Autowired private VerificationAttemptRepository verificationAttemptRepository;
    @Autowired private IncidentRepository incidentRepository;
    @Autowired private AuditLogRepository auditLogRepository;

    @Test
    void stationEnforcesSessionConcurrencyErrorYellowRedAndBypassRules() throws Exception {
        User staff = userRepository.findByUsernameIgnoreCase("staff01").orElseThrow();
        Proctor proctor = proctorRepository.findByUserUsernameIgnoreCase("proctor01").orElseThrow();
        byte[] sampleJpg = createSampleJpeg(300, 300);

        // Chuẩn bị 3 sinh viên có ảnh duyệt + embedding:
        // SV_ST1 (Xanh), SV_ST2 (Lỗi -> Vàng -> Đỏ -> Duyệt tay), SV_ST3 (Lối không dùng mặt)
        Student sv1 = ensureApprovedStudent("SV_ST1", "sv_st1@exam.local", false, staff, sampleJpg);
        Student sv2 = ensureApprovedStudent("SV_ST2", "sv_st2@exam.local", false, staff, sampleJpg);
        Student sv3 = ensureApprovedStudent("SV_ST3", "sv_st3@exam.local", true, staff, sampleJpg);
        Student sv4 = ensureApprovedStudent("SV_SPOOF", "sv_spoof@exam.local", false, staff, sampleJpg);

        LocalDate today = LocalDate.now();
        LocalTime nowStart = LocalTime.now().minusMinutes(10);
        LocalTime nowEnd = LocalTime.now().plusMinutes(90);
        if (nowEnd.isBefore(nowStart)) {
            nowStart = LocalTime.of(0, 1);
            nowEnd = LocalTime.of(23, 58);
        }

        Exam exam = examDataService.createExam("ST-2026", "Kỳ thi Trạm quét", "2026-1",
                today.minusDays(1), today.plusDays(1), staff, null);
        Subject subject = examDataService.createSubject("ST101", "Môn Trạm quét", 90, staff, null);
        ExamShift shift = examDataService.createShift(exam.getId(), subject.getId(), "ST-CA1",
                today, nowStart, nowEnd, 30, 15, staff, null);
        Room room = examDataService.createRoom("ST-P101", "Nhà A", 40, 2, staff, null);
        ExamRoomSession session = ticketService.ensureRoomSession(shift.getId(), room.getId(), staff, null);

        ExamTicket t1 = issueTicketFor(exam, subject, sv1, session, "S01", staff);
        ExamTicket t2 = issueTicketFor(exam, subject, sv2, session, "S02", staff);
        ExamTicket t3 = issueTicketFor(exam, subject, sv3, session, "S03", staff);
        ExamTicket t4 = issueTicketFor(exam, subject, sv4, session, "S04", staff);

        // Phân công giám thị -> check-in -> mở trạm quét
        scanStationService.assignProctorManually(session.getId(), proctor.getId(), ProctorRoleInRoom.CHIEF, staff, null);

        mockMvc.perform(post("/proctor/sessions/" + session.getId() + "/checkin")
                        .with(user("proctor01").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        mockMvc.perform(post("/proctor/sessions/" + session.getId() + "/open-station")
                        .with(user("proctor01").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        mockMvc.perform(get("/proctor/sessions/" + session.getId() + "/station")
                        .with(user("proctor01").roles("PROCTOR")))
                .andExpect(status().isOk())
                .andExpect(view().name("proctor/station"));

        // 1. Gửi ảnh khi KHÔNG có phiên quét mặt -> từ chối 403
        mockMvc.perform(multipart("/api/station/face-verify")
                        .file(new MockMultipartFile("file", "live.jpg", "image/jpeg", sampleJpg))
                        .param("roomSessionId", String.valueOf(session.getId()))
                        .param("deviceFingerprint", "DEV-A")
                        .with(user("proctor01").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reasonCode").value("NO_ACTIVE_SCAN_SESSION"));

        // 2. Quét QR hợp lệ cho t1 trên DEV-A -> mở phiên ngắn; DEV-B quét cùng vé phải bị chặn!
        String qr1 = ticketService.buildQrPayload(t1);
        ScanStationService.QrScanResponse qrOpen1 = scanStationService.openScanSessionFromQr(
                session.getId(), proctor, qr1, "DEV-A", LocalDateTime.of(today, nowStart.plusMinutes(5)), null);
        assertThat(qrOpen1.ok()).isTrue();
        assertThat(qrOpen1.sessionToken()).isNotBlank();

        ScanStationService.QrScanResponse concurrentReject = scanStationService.openScanSessionFromQr(
                session.getId(), proctor, qr1, "DEV-B", LocalDateTime.of(today, nowStart.plusMinutes(5)), null);
        assertThat(concurrentReject.ok()).isFalse();
        assertThat(concurrentReject.reasonCode()).isEqualTo("CONCURRENT_DEVICE_CONFLICT");

        // 3. Lỗi quét mặt (0 khuôn mặt) -> KHÔNG khóa vé, trả về ISSUED
        NEXT_FACE_COUNT.set(0);
        ScanStationService.FaceVerifyResponse errRes = scanStationService.verifyFaceInSession(
                session.getId(), proctor, qrOpen1.sessionToken(), "DEV-A", sampleJpg, "live.jpg", null);
        assertThat(errRes.decision()).isEqualTo("ERROR");
        assertThat(errRes.ticketLocked()).isFalse();
        ExamTicket t1AfterErr = examTicketRepository.findById(t1.getId()).orElseThrow();
        assertThat(t1AfterErr.getStatus()).isEqualTo(TicketStatus.ISSUED);
        assertThat(t1AfterErr.getRetryCount()).isZero();

        // 4. Quét lại QR cho t1, so khớp Xanh -> điểm danh & KHÓA VÉ; quét lại lần nữa bị từ chối
        ScanStationService.QrScanResponse qrOpen1b = scanStationService.openScanSessionFromQr(
                session.getId(), proctor, qr1, "DEV-A", LocalDateTime.of(today, nowStart.plusMinutes(6)), null);
        NEXT_FACE_COUNT.set(1);
        NEXT_SIMILARITY.set(0.72);
        ScanStationService.FaceVerifyResponse greenRes = scanStationService.verifyFaceInSession(
                session.getId(), proctor, qrOpen1b.sessionToken(), "DEV-A", sampleJpg, "live.jpg", null);
        assertThat(greenRes.decision()).isEqualTo("GREEN");
        assertThat(greenRes.ticketLocked()).isTrue();
        assertThat(examTicketRepository.findById(t1.getId()).orElseThrow().getStatus())
                .isEqualTo(TicketStatus.VERIFIED_GREEN);

        ScanStationService.QrScanResponse rescanAfterGreen = scanStationService.openScanSessionFromQr(
                session.getId(), proctor, qr1, "DEV-A", LocalDateTime.of(today, nowStart.plusMinutes(7)), null);
        assertThat(rescanAfterGreen.ok()).isFalse();
        assertThat(rescanAfterGreen.reasonCode()).isEqualTo("ALREADY_CHECKED_IN");

        // 5. SV2: Vàng lần 1 -> thử lại lần 2 vẫn Vàng -> chuyển Đỏ -> Giám thị xem ảnh thẻ & duyệt thủ công có lý do
        String qr2 = ticketService.buildQrPayload(t2);
        ScanStationService.QrScanResponse qrOpen2 = scanStationService.openScanSessionFromQr(
                session.getId(), proctor, qr2, "DEV-A", LocalDateTime.of(today, nowStart.plusMinutes(8)), null);
        NEXT_SIMILARITY.set(0.36); // Vùng Vàng (0.32..0.42)
        ScanStationService.FaceVerifyResponse yellowRes = scanStationService.verifyFaceInSession(
                session.getId(), proctor, qrOpen2.sessionToken(), "DEV-A", sampleJpg, "live.jpg", null);
        assertThat(yellowRes.decision()).isEqualTo("YELLOW");
        assertThat(yellowRes.nextSessionToken()).isNotBlank();
        assertThat(examTicketRepository.findById(t2.getId()).orElseThrow().getStatus())
                .isEqualTo(TicketStatus.RETRY_YELLOW);

        // Thử lại lần 2 vẫn 0.36 -> chuyển Đỏ
        ScanStationService.FaceVerifyResponse redRes = scanStationService.verifyFaceInSession(
                session.getId(), proctor, yellowRes.nextSessionToken(), "DEV-A", sampleJpg, "live.jpg", null);
        assertThat(redRes.decision()).isEqualTo("RED");
        assertThat(examTicketRepository.findById(t2.getId()).orElseThrow().getStatus())
                .isEqualTo(TicketStatus.FLAGGED_RED);

        // Giám thị xem ảnh thẻ giải mã của ca Đỏ
        mockMvc.perform(get("/proctor/sessions/" + session.getId() + "/tickets/" + t2.getId() + "/student-photo")
                        .with(user("proctor01").roles("PROCTOR")))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/jpeg"));

        // Bắt buộc có lý do khi xử lý ca Đỏ; gửi thiếu lý do bị 400
        mockMvc.perform(post("/api/station/red-resolve")
                        .with(user("proctor01").roles("PROCTOR"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomSessionId\":" + session.getId() + ",\"ticketId\":" + t2.getId()
                                + ",\"action\":\"APPROVE\",\"method\":\"MANUAL_OVERRIDE\",\"reason\":\"\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/station/red-resolve")
                        .with(user("proctor01").roles("PROCTOR"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomSessionId\":" + session.getId() + ",\"ticketId\":" + t2.getId()
                                + ",\"action\":\"APPROVE\",\"method\":\"MANUAL_OVERRIDE\",\"reason\":\"Đã đối chiếu CCCD khớp thí sinh\"}"))
                .andExpect(status().isOk());
        assertThat(examTicketRepository.findById(t2.getId()).orElseThrow().getStatus())
                .isEqualTo(TicketStatus.MANUAL_APPROVED);

        // 6. SV3: Lối không dùng mặt -> quét QR tự chuyển FLAGGED_RED, giám thị xác nhận NO_FACE_BYPASS
        String qr3 = ticketService.buildQrPayload(t3);
        ScanStationService.QrScanResponse bypassQr = scanStationService.openScanSessionFromQr(
                session.getId(), proctor, qr3, "DEV-A", LocalDateTime.of(today, nowStart.plusMinutes(9)), null);
        assertThat(bypassQr.ok()).isFalse();
        assertThat(bypassQr.reasonCode()).isEqualTo("NO_FACE_BYPASS_REQUIRED");
        assertThat(bypassQr.requiresManualReview()).isTrue();

        scanStationService.resolveRedOrBypassCase(session.getId(), proctor, t3.getId(),
                "APPROVE", VerifiedMethod.NO_FACE_BYPASS, "Xác nhận CCCD theo lối không dùng mặt", null);
        ExamTicket t3Final = examTicketRepository.findById(t3.getId()).orElseThrow();
        assertThat(t3Final.getStatus()).isEqualTo(TicketStatus.MANUAL_APPROVED);
        assertThat(t3Final.getVerifiedMethod()).isEqualTo(VerifiedMethod.NO_FACE_BYPASS);

        assertThat(incidentRepository.countByRoomSessionId(session.getId())).isEqualTo(2);

        // 7. Giả mạo (ảnh in / video): similarity cao (0.88) nhưng liveness_score thấp (0.12) -> phải ra Đỏ + tạo sự cố SPOOF_ATTEMPT
        String qr4 = ticketService.buildQrPayload(t4);
        ScanStationService.QrScanResponse spoofQr = scanStationService.openScanSessionFromQr(
                session.getId(), proctor, qr4, "DEV-A", LocalDateTime.of(today, nowStart.plusMinutes(10)), null);
        assertThat(spoofQr.ok()).isTrue();
        NEXT_FACE_COUNT.set(1);
        NEXT_SIMILARITY.set(0.88);
        NEXT_LIVENESS.set(0.12);
        ScanStationService.FaceVerifyResponse spoofRes = scanStationService.verifyFaceInSession(
                session.getId(), proctor, spoofQr.sessionToken(), "DEV-A", sampleJpg, "spoof.jpg", null);
        assertThat(spoofRes.decision()).isEqualTo("RED");
        assertThat(spoofRes.reasonCode()).isEqualTo("SPOOF_SUSPECTED");
        assertThat(examTicketRepository.findById(t4.getId()).orElseThrow().getStatus())
                .isEqualTo(TicketStatus.FLAGGED_RED);
        assertThat(incidentRepository.findByRoomSessionIdOrderByCreatedAtDesc(session.getId()))
                .anyMatch(inc -> inc.getIncidentType() == IncidentType.SPOOF_ATTEMPT);
        NEXT_LIVENESS.set(0.92);

        assertThat(verificationAttemptRepository.findTop20ByRoomSessionIdOrderByCreatedAtDesc(session.getId()))
                .hasSizeGreaterThanOrEqualTo(5);
        assertThat(auditLogRepository.findAll().stream().map(AuditLog::getAction).toList())
                .contains("PROCTOR_CHECKIN", "STATION_OPEN", "FACE_REJECTED_NO_SESSION",
                        "CONCURRENT_TICKET_DETECTED", "STATION_CHECKIN_GREEN",
                        "STATION_CHECKIN_YELLOW", "STATION_CHECKIN_RED", "RED_CASE_MANUAL_APPROVED");
    }

    private Student ensureApprovedStudent(String code, String email, boolean noFaceBypass,
                                          User staff, byte[] sampleJpg) {
        Student student = studentRepository.findByStudentCodeIgnoreCase(code).orElseGet(() -> {
            Student s = examDataService.createStudent(code, "Sinh viên " + code, email,
                    "0907000000", "D22", "CNTT", LocalDate.of(2004, 1, 1), "001204001122", staff, null);
            if (noFaceBypass) {
                examDataService.toggleStudentNoFaceBypass(s.getId(), staff, null);
            }
            return studentRepository.findById(s.getId()).orElseThrow();
        });
        if (!noFaceBypass && faceProfileService.getActiveApprovedProfile(student.getId()).isEmpty()) {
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
