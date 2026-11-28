package com.exam;

import com.exam.model.AuditLog;
import com.exam.model.FaceApprovalStatus;
import com.exam.model.FaceProfile;
import com.exam.model.Student;
import com.exam.repository.AuditLogRepository;
import com.exam.repository.FaceProfileRepository;
import com.exam.repository.StudentRepository;
import com.exam.service.FaceMatchingService;
import com.exam.service.PythonFaceClient;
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

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FaceMatchingIntegrationTest {

    @TempDir
    static Path tempFaceDir;

    private static HttpServer mockPythonServer;
    private static final AtomicReference<Double> NEXT_SIMILARITY = new AtomicReference<>(0.75);
    private static final AtomicReference<Double> NEXT_QUALITY_SCORE = new AtomicReference<>(0.85);
    private static final AtomicReference<List<String>> NEXT_QUALITY_ISSUES = new AtomicReference<>(List.of());
    private static final AtomicReference<Integer> NEXT_FACE_COUNT = new AtomicReference<>(1);

    @DynamicPropertySource
    static void registerDynamicProps(DynamicPropertyRegistry registry) throws IOException {
        mockPythonServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ObjectMapper mapper = new ObjectMapper();
        double[] fixedVec = new double[128];
        fixedVec[0] = 1.0;

        mockPythonServer.createContext("/face/quality", exchange -> {
            byte[] body = mapper.writeValueAsBytes(Map.of(
                    "face_count", 1,
                    "width", 300,
                    "height", 300,
                    "quality_score", NEXT_QUALITY_SCORE.get(),
                    "issues", NEXT_QUALITY_ISSUES.get()
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        mockPythonServer.createContext("/face/extract", exchange -> {
            byte[] body = mapper.writeValueAsBytes(Map.of(
                    "face_count", 1,
                    "embedding", fixedVec,
                    "dim", 128,
                    "model_version", "opencv-zoo-sface-2021dec-apache2",
                    "latency_ms", 12
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        mockPythonServer.createContext("/face/verify", exchange -> {
            int fc = NEXT_FACE_COUNT.get();
            Map<String, Object> payload = fc == 1
                    ? Map.of(
                    "face_count", 1,
                    "similarity", NEXT_SIMILARITY.get(),
                    "quality_score", 0.82,
                    "issues", List.of(),
                    "model_version", "opencv-zoo-sface-2021dec-apache2",
                    "latency_ms", 15
            )
                    : Map.of(
                    "face_count", fc,
                    "quality_score", 0.2,
                    "issues", List.of("NO_FACE_DETECTED"),
                    "model_version", "opencv-zoo-sface-2021dec-apache2",
                    "latency_ms", 10
            );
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

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private StudentRepository studentRepository;

    @Autowired
    private FaceProfileRepository faceProfileRepository;

    @Autowired
    private FaceMatchingService faceMatchingService;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Test
    void decisionMatrixCoversGreenYellowRedAndErrors() {
        // 1. Xanh khi >= 0.42
        FaceMatchingService.MatchOutcome green = faceMatchingService.decide(
                new PythonFaceClient.VerifyMetricsResult(true, 1, 0.45, null, 0.9, List.of(), "sface", 10, null), 0);
        assertThat(green.decision()).isEqualTo(FaceMatchingService.MatchDecision.GREEN);

        // 2. Vàng ở lần 1 khi 0.32 <= sim < 0.42; Đỏ nếu là lần thử lại
        FaceMatchingService.MatchOutcome yellow = faceMatchingService.decide(
                new PythonFaceClient.VerifyMetricsResult(true, 1, 0.36, null, 0.8, List.of(), "sface", 10, null), 0);
        assertThat(yellow.decision()).isEqualTo(FaceMatchingService.MatchDecision.YELLOW);

        FaceMatchingService.MatchOutcome yellowRetryFail = faceMatchingService.decide(
                new PythonFaceClient.VerifyMetricsResult(true, 1, 0.36, null, 0.8, List.of(), "sface", 10, null), 1);
        assertThat(yellowRetryFail.decision()).isEqualTo(FaceMatchingService.MatchDecision.RED);
        assertThat(yellowRetryFail.reasonCode()).isEqualTo("RETRY_FAILED");

        // 3. Đỏ khi < 0.32
        FaceMatchingService.MatchOutcome red = faceMatchingService.decide(
                new PythonFaceClient.VerifyMetricsResult(true, 1, 0.25, null, 0.8, List.of(), "sface", 10, null), 0);
        assertThat(red.decision()).isEqualTo(FaceMatchingService.MatchDecision.RED);

        // 3b. Giả mạo (liveness < 0.50 dù similarity cao 0.90) -> Đỏ SPOOF_SUSPECTED
        FaceMatchingService.MatchOutcome spoofRed = faceMatchingService.decide(
                new PythonFaceClient.VerifyMetricsResult(true, 1, 0.90, 0.20, 0.9, List.of(), "sface", 10, null), 0);
        assertThat(spoofRed.decision()).isEqualTo(FaceMatchingService.MatchDecision.RED);
        assertThat(spoofRed.reasonCode()).isEqualTo("SPOOF_SUSPECTED");

        // 4. Lỗi chưa khóa vé khi 0 mặt / nhiều mặt / dịch vụ AI tắt
        assertThat(faceMatchingService.decide(
                new PythonFaceClient.VerifyMetricsResult(true, 0, null, null, 0.2, List.of(), "sface", 5, null), 0).decision())
                .isEqualTo(FaceMatchingService.MatchDecision.ERROR);
        assertThat(faceMatchingService.decide(
                new PythonFaceClient.VerifyMetricsResult(true, 2, null, null, 0.5, List.of(), "sface", 5, null), 0).decision())
                .isEqualTo(FaceMatchingService.MatchDecision.ERROR);
        assertThat(faceMatchingService.decide(
                new PythonFaceClient.VerifyMetricsResult(false, -1, null, null, null, List.of(), null, 0, "down"), 0).decision())
                .isEqualTo(FaceMatchingService.MatchDecision.ERROR);
    }

    @Test
    void approveExtractsEncryptedEmbeddingAndRunsOneToOneMatch() throws Exception {
        Student sv001 = studentRepository.findByUserUsernameIgnoreCase("sv001").orElseThrow();
        byte[] sampleJpg = createSampleJpeg(300, 300);

        mockMvc.perform(post("/student/consent/agree")
                        .param("retentionDays", "180")
                        .with(user("sv001").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        // Kiểm thử B9: từ chối ảnh thẻ kém chất lượng (mờ / điểm < minPhotoQuality)
        NEXT_QUALITY_SCORE.set(0.28);
        NEXT_QUALITY_ISSUES.set(List.of("BLURRY_IMAGE", "AI_LOW_QUALITY"));
        mockMvc.perform(multipart("/student/photo/upload")
                        .file(new MockMultipartFile("file", "blur.jpg", "image/jpeg", sampleJpg))
                        .with(user("sv001").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("errorMsg"));
        NEXT_QUALITY_SCORE.set(0.85);
        NEXT_QUALITY_ISSUES.set(List.of());

        mockMvc.perform(multipart("/student/photo/upload")
                        .file(new MockMultipartFile("file", "card.jpg", "image/jpeg", sampleJpg))
                        .with(user("sv001").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        FaceProfile pending = faceProfileRepository.findByStudentIdOrderByCreatedAtDesc(sv001.getId()).get(0);
        mockMvc.perform(post("/staff/photos/" + pending.getId() + "/approve")
                        .with(user("staff01").roles("STAFF"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        FaceProfile approved = faceProfileRepository.findById(pending.getId()).orElseThrow();
        assertThat(approved.getApprovalStatus()).isEqualTo(FaceApprovalStatus.APPROVED);
        assertThat(approved.getEmbeddingEncrypted()).isNotNull();
        assertThat(approved.getEmbeddingIv()).hasSize(12);
        assertThat(approved.getModelVersion()).isEqualTo("opencv-zoo-sface-2021dec-apache2");
        assertThat(new String(approved.getEmbeddingEncrypted(), StandardCharsets.UTF_8)).doesNotContain("[1.0");

        // Kiểm thử trang /staff/face-matching/test với similarity=0.68 -> GREEN
        NEXT_FACE_COUNT.set(1);
        NEXT_SIMILARITY.set(0.68);
        mockMvc.perform(multipart("/staff/face-matching/test")
                        .file(new MockMultipartFile("file", "probe.jpg", "image/jpeg", sampleJpg))
                        .param("studentId", String.valueOf(sv001.getId()))
                        .param("retryCount", "0")
                        .with(user("staff01").roles("STAFF"))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(view().name("staff/face-matching"))
                .andExpect(model().attributeExists("outcome"));

        List<String> actions = auditLogRepository.findAll().stream().map(AuditLog::getAction).toList();
        assertThat(actions).contains("UPLOAD_FACE_PHOTO_REJECTED_QUALITY", "APPROVE_FACE_PHOTO", "TEST_FACE_MATCH_1_TO_1");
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
