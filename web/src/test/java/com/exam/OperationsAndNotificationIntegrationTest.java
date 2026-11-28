package com.exam;

import com.exam.model.*;
import com.exam.repository.*;
import com.exam.service.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OperationsAndNotificationIntegrationTest {

    @TempDir
    static Path tempFaceDir;

    private static HttpServer mockPythonServer;
    private static final AtomicReference<Double> NEXT_SIMILARITY = new AtomicReference<>(0.75);
    private static final AtomicReference<Double> NEXT_LIVENESS = new AtomicReference<>(0.94);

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
            byte[] body = mapper.writeValueAsBytes(Map.of(
                    "face_count", 1,
                    "similarity", NEXT_SIMILARITY.get(),
                    "liveness_score", NEXT_LIVENESS.get(),
                    "quality_score", 0.88,
                    "issues", List.of(),
                    "model_version", "opencv-zoo-sface-2021dec-apache2",
                    "latency_ms", 12
            ));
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
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private StudentRepository studentRepository;
    @Autowired private ExamDataService examDataService;
    @Autowired private FaceProfileService faceProfileService;
    @Autowired private TicketService ticketService;
    @Autowired private ScheduleService scheduleService;
    @Autowired private ScanStationService scanStationService;
    @Autowired private NotificationService notificationService;
    @Autowired private RecheckTaskRepository recheckTaskRepository;
    @Autowired private RoomReportRepository roomReportRepository;
    @Autowired private IncidentRepository incidentRepository;
    @Autowired private VerificationAttemptRepository verificationAttemptRepository;

    @Test
    void recheckWithoutQrIncidentsReportsMonitorAndNotificationsWorkEndToEnd() throws Exception {
        User staff = userRepository.findByUsernameIgnoreCase("staff01").orElseThrow();
        Proctor proctor = examDataService.createProctor("GV_OPS", "Giám thị Vận hành",
                "gv_ops@exam.local", "0909111222", "CNTT", 4, staff, null);
        byte[] sampleJpg = createSampleJpeg(300, 300);

        Student sv1 = ensureApprovedStudent("SV_OPS1", "sv_ops1@exam.local", false, staff, sampleJpg);
        Student sv2 = ensureApprovedStudent("SV_OPS2", "sv_ops2@exam.local", false, staff, sampleJpg);
        Student sv3 = ensureApprovedStudent("SV_OPS3", "sv_ops3@exam.local", true, staff, sampleJpg);

        LocalDate today = LocalDate.now();
        LocalTime nowStart = LocalTime.now().minusMinutes(10);
        LocalTime nowEnd = LocalTime.now().plusMinutes(90);
        if (nowEnd.isBefore(nowStart)) {
            nowStart = LocalTime.of(0, 1);
            nowEnd = LocalTime.of(23, 58);
        }

        Exam exam = examDataService.createExam("OPS-2026", "Kỳ thi Giám sát B11", "2026-1",
                today.minusDays(1), today.plusDays(1), staff, null);
        Subject subject = examDataService.createSubject("OPS101", "Môn Vận hành", 90, staff, null);
        ExamShift shift = examDataService.createShift(exam.getId(), subject.getId(), "OPS-CA1",
                today, nowStart, nowEnd, 30, 15, staff, null);
        Room room = examDataService.createRoom("OPS-P201", "Nhà B", 40, 2, staff, null);
        ExamRoomSession session = ticketService.ensureRoomSession(shift.getId(), room.getId(), staff, null);

        ExamTicket t1 = issueTicketFor(exam, subject, sv1, session, "S01", staff);
        ExamTicket t2 = issueTicketFor(exam, subject, sv2, session, "S02", staff);
        ExamTicket t3 = issueTicketFor(exam, subject, sv3, session, "S03", staff);

        scheduleService.manualAssignProctor(session.getId(), proctor.getId(), ProctorRoleInRoom.CHIEF, staff, null);

        // 1. Kiểm tra thông báo tự động cho Sinh viên (duyệt ảnh + cấp vé) & Giám thị (phân công)
        assertThat(notificationService.listForUser(sv1.getUser().getId()))
                .extracting(Notification::getTitle)
                .anyMatch(title -> title.contains("Ảnh thẻ khuôn mặt đã được duyệt"))
                .anyMatch(title -> title.contains("Đã cấp vé dự thi QR"));
        assertThat(notificationService.listForUser(proctor.getUser().getId()))
                .extracting(Notification::getTitle)
                .anyMatch(title -> title.contains("Phân công coi thi"));

        mockMvc.perform(get("/notifications").with(user("sv_ops1").roles("STUDENT")))
                .andExpect(status().isOk())
                .andExpect(view().name("notifications"));
        mockMvc.perform(post("/notifications/read-all")
                        .with(user("sv_ops1").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());
        assertThat(notificationService.countUnread(sv1.getUser().getId())).isZero();

        // 2. Giám thị check-in, mở trạm và hoàn tất điểm danh vào phòng
        mockMvc.perform(post("/proctor/sessions/" + session.getId() + "/checkin")
                        .with(user("gv_ops").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());
        mockMvc.perform(post("/proctor/sessions/" + session.getId() + "/open-station")
                        .with(user("gv_ops").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        checkInGreen(session.getId(), proctor, t1, today, nowStart.plusMinutes(2), sampleJpg);
        checkInGreen(session.getId(), proctor, t2, today, nowStart.plusMinutes(3), sampleJpg);
        scanStationService.resolveRedOrBypassCase(session.getId(), proctor, t3.getId(),
                "APPROVE", VerifiedMethod.NO_FACE_BYPASS, "Miễn nhận diện mặt hợp lệ", null);

        // 3. RBAC & Quét lại ngẫu nhiên + ca đáng ngờ KHÔNG DÙNG QR
        mockMvc.perform(get("/proctor/sessions/" + session.getId() + "/recheck")
                        .with(user("staff01").roles("STAFF")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/proctor/sessions/" + session.getId() + "/recheck")
                        .with(user("gv_ops").roles("PROCTOR")))
                .andExpect(status().isOk())
                .andExpect(view().name("proctor/recheck"));

        mockMvc.perform(post("/proctor/sessions/" + session.getId() + "/recheck/random")
                        .param("count", "1")
                        .with(user("gv_ops").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        List<RecheckTask> afterRandom = recheckTaskRepository.findByRoomSessionIdOrderBySelectedAtDesc(session.getId());
        assertThat(afterRandom).hasSize(1);
        RecheckTask randomTask = afterRandom.get(0);
        assertThat(randomTask.getTriggerType()).isEqualTo(RecheckTriggerType.RANDOM);
        assertThat(randomTask.getTicket().getId()).isNotEqualTo(t3.getId());

        Long otherTicketId = randomTask.getTicket().getId().equals(t1.getId()) ? t2.getId() : t1.getId();
        mockMvc.perform(post("/proctor/sessions/" + session.getId() + "/recheck/suspicious")
                        .param("ticketId", String.valueOf(otherTicketId))
                        .param("reason", "Nghi vấn đội mũ che mặt")
                        .with(user("gv_ops").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        RecheckTask suspiciousTask = recheckTaskRepository.findByRoomSessionIdOrderBySelectedAtDesc(session.getId())
                .stream()
                .filter(rt -> rt.getTriggerType() == RecheckTriggerType.SUSPICIOUS_MANUAL)
                .findFirst()
                .orElseThrow();

        // Quét lại ngẫu nhiên ĐẠT (không truyền qrPayload hay sessionToken)
        NEXT_SIMILARITY.set(0.76);
        NEXT_LIVENESS.set(0.95);
        MvcResult greenRecheckRes = mockMvc.perform(multipart("/api/station/recheck-verify")
                        .file(new MockMultipartFile("file", "recheck1.jpg", "image/jpeg", sampleJpg))
                        .param("roomSessionId", String.valueOf(session.getId()))
                        .param("taskId", String.valueOf(randomTask.getId()))
                        .with(user("gv_ops").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode greenJson = objectMapper.readTree(greenRecheckRes.getResponse().getContentAsString());
        assertThat(greenJson.get("ok").asBoolean()).isTrue();
        assertThat(greenJson.get("status").asText()).isEqualTo("COMPLETED_GREEN");

        // Quét lại ca đáng ngờ KHÔNG KHỚP -> COMPLETED_RED + Incident CRITICAL + Thông báo cho Khảo thí
        NEXT_SIMILARITY.set(0.22);
        MvcResult redRecheckRes = mockMvc.perform(multipart("/api/station/recheck-verify")
                        .file(new MockMultipartFile("file", "recheck2.jpg", "image/jpeg", sampleJpg))
                        .param("roomSessionId", String.valueOf(session.getId()))
                        .param("taskId", String.valueOf(suspiciousTask.getId()))
                        .with(user("gv_ops").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode redJson = objectMapper.readTree(redRecheckRes.getResponse().getContentAsString());
        assertThat(redJson.get("ok").asBoolean()).isFalse();
        assertThat(redJson.get("status").asText()).isEqualTo("COMPLETED_RED");
        assertThat(redJson.get("decision").asText()).isEqualTo("RED");

        assertThat(verificationAttemptRepository.findTop20ByRoomSessionIdOrderByCreatedAtDesc(session.getId()))
                .extracting(VerificationAttempt::getAttemptType)
                .contains(AttemptType.RANDOM_RECHECK, AttemptType.SUSPICIOUS_RECHECK);

        // 4. Giám thị ghi sự cố thủ công + Xác nhận biên bản phòng thi
        mockMvc.perform(post("/proctor/sessions/" + session.getId() + "/incidents")
                        .param("incidentType", "TECHNICAL_ERROR")
                        .param("severity", "HIGH")
                        .param("description", "Mất điện dự phòng trong 2 phút")
                        .param("actionTaken", "Bù giờ 2 phút cuối ca")
                        .param("back", "report")
                        .with(user("gv_ops").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        mockMvc.perform(get("/proctor/sessions/" + session.getId() + "/report")
                        .with(user("gv_ops").roles("PROCTOR")))
                .andExpect(status().isOk())
                .andExpect(view().name("proctor/report"));

        mockMvc.perform(post("/proctor/sessions/" + session.getId() + "/report/confirm")
                        .param("summaryNote", "Hoàn tất ca thi, phát hiện 1 ca quét lại nghi ngờ.")
                        .with(user("gv_ops").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        RoomReport report = roomReportRepository.findByRoomSessionId(session.getId()).orElseThrow();
        assertThat(report.getStatus()).isEqualTo(RoomReportStatus.CONFIRMED);
        assertThat(report.getTotalAssigned()).isEqualTo(3);
        assertThat(report.getTotalCheckedInGreen()).isEqualTo(2);
        assertThat(report.getTotalManualApproved()).isEqualTo(1);
        assertThat(report.getTotalRejectedOrAbsent()).isZero();
        assertThat(report.getTotalIncidents()).isEqualTo(3); // bypass + red recheck + manual technical error
        assertThat(report.getTotalRechecks()).isEqualTo(2);

        assertThat(incidentRepository.findByRoomSessionIdOrderByCreatedAtDesc(session.getId()))
                .anyMatch(inc -> inc.getIncidentType() == IncidentType.IMPERSONATION_SUSPECTED
                        && inc.getSeverity() == IncidentSeverity.CRITICAL);

        // Khảo thí nhận đầy đủ thông báo tự động
        assertThat(notificationService.listForUser(staff.getId()))
                .extracting(Notification::getTitle)
                .anyMatch(t -> t.contains("NGHI THI HỘ"))
                .anyMatch(t -> t.contains("Sự cố mức HIGH"))
                .anyMatch(t -> t.contains("Biên bản phòng"));

        // 5. Khảo thí theo dõi realtime + Chốt biên bản + Xuất CSV
        mockMvc.perform(get("/staff/monitor").with(user("gv_ops").roles("PROCTOR")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/staff/monitor").param("examId", String.valueOf(exam.getId()))
                        .with(user("staff01").roles("STAFF")))
                .andExpect(status().isOk())
                .andExpect(view().name("staff/monitor"));

        MvcResult monitorJsonRes = mockMvc.perform(get("/staff/monitor/data")
                        .param("examId", String.valueOf(exam.getId()))
                        .with(user("staff01").roles("STAFF")))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode monitorJson = objectMapper.readTree(monitorJsonRes.getResponse().getContentAsString());
        assertThat(monitorJson.get("rows").toString()).contains("OPS-P201");
        assertThat(monitorJson.get("incidents").toString()).contains("Mất điện dự phòng trong 2 phút");

        mockMvc.perform(get("/staff/reports").param("examId", String.valueOf(exam.getId()))
                        .with(user("staff01").roles("STAFF")))
                .andExpect(status().isOk())
                .andExpect(view().name("staff/reports"));

        mockMvc.perform(post("/staff/reports/" + report.getId() + "/lock")
                        .param("examId", String.valueOf(exam.getId()))
                        .with(user("staff01").roles("STAFF"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());
        assertThat(roomReportRepository.findById(report.getId()).orElseThrow().getStatus())
                .isEqualTo(RoomReportStatus.LOCKED);

        // Sau khi Khảo thí đã chốt, giám thị không thể xác nhận ghi đè nữa
        mockMvc.perform(post("/proctor/sessions/" + session.getId() + "/report/confirm")
                        .param("summaryNote", "Thử ghi đè sau khi chốt")
                        .with(user("gv_ops").roles("PROCTOR"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("errorMsg"));

        MvcResult csvRes = mockMvc.perform(get("/staff/reports/export.csv")
                        .param("examId", String.valueOf(exam.getId()))
                        .with(user("staff01").roles("STAFF")))
                .andExpect(status().isOk())
                .andReturn();
        String csvBody = new String(csvRes.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(csvBody).startsWith("\uFEFF");
        assertThat(csvBody).contains("OPS-P201", "OPS-CA1", "Hoàn tất ca thi");
    }

    private void checkInGreen(Long sessionId, Proctor proctor, ExamTicket ticket,
                              LocalDate date, LocalTime scanTime, byte[] sampleJpg) {
        String qr = ticketService.buildQrPayload(ticket);
        ScanStationService.QrScanResponse openRes = scanStationService.openScanSessionFromQr(
                sessionId, proctor, qr, "DEV-OPS", LocalDateTime.of(date, scanTime), null);
        assertThat(openRes.ok()).isTrue();
        NEXT_SIMILARITY.set(0.75);
        NEXT_LIVENESS.set(0.95);
        ScanStationService.FaceVerifyResponse verifyRes = scanStationService.verifyFaceInSession(
                sessionId, proctor, openRes.sessionToken(), "DEV-OPS", sampleJpg, "entry.jpg", null);
        assertThat(verifyRes.decision()).isEqualTo("GREEN");
    }

    private Student ensureApprovedStudent(String code, String email, boolean noFaceBypass,
                                          User staff, byte[] sampleJpg) {
        Student student = studentRepository.findByStudentCodeIgnoreCase(code).orElseGet(() -> {
            Student s = examDataService.createStudent(code, "Sinh viên " + code, email,
                    "0907000000", "D22", "CNTT", LocalDate.of(2004, 1, 1), "001204009988", staff, null);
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
