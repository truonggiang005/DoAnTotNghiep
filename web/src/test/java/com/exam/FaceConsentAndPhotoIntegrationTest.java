package com.exam;

import com.exam.model.*;
import com.exam.repository.*;
import com.exam.service.ExamDataService;
import com.exam.service.FaceProfileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FaceConsentAndPhotoIntegrationTest {

    @TempDir
    static Path tempFaceDir;

    @DynamicPropertySource
    static void overrideStorageDir(DynamicPropertyRegistry registry) {
        registry.add("app.storage.face-dir", () -> tempFaceDir.toAbsolutePath().toString());
        registry.add("app.face.base-url", () -> "http://127.0.0.1:1");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private FaceConsentRepository faceConsentRepository;

    @Autowired
    private FaceProfileRepository faceProfileRepository;

    @Autowired
    private StudentRepository studentRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private ExamDataService examDataService;

    @Autowired
    private FaceProfileService faceProfileService;

    @Autowired
    private UserRepository userRepository;

    @Test
    void fullConsentEncryptedUploadApprovalRevokeAndPurgeLifecycle() throws Exception {
        Student sv001 = studentRepository.findByUserUsernameIgnoreCase("sv001").orElseThrow();
        User staff01 = userRepository.findByUsernameIgnoreCase("staff01").orElseThrow();

        // Tạo thêm SV thứ 2 để test cô lập quyền xem ảnh
        if (!studentRepository.existsByStudentCodeIgnoreCase("SV_OTHER")) {
            examDataService.createStudent("SV_OTHER", "Sinh Viên Khác", "svother@exam.local",
                    "0909000999", "D22", "CNTT", null, null, staff01, null);
        }

        byte[] validJpg = createSampleJpeg(300, 300);

        // 1. Chưa đồng ý dùng dữ liệu mặt -> chặn upload và ghi audit log
        mockMvc.perform(multipart("/student/photo/upload")
                        .file(new MockMultipartFile("file", "card.jpg", "image/jpeg", validJpg))
                        .with(user("sv001").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/student/photo"))
                .andExpect(flash().attributeExists("errorMsg"));

        assertThat(faceProfileRepository.findByStudentIdOrderByCreatedAtDesc(sv001.getId())).isEmpty();

        // 2. Sinh viên xác nhận đồng ý (thời hạn 90 ngày)
        mockMvc.perform(post("/student/consent/agree")
                        .param("retentionDays", "90")
                        .with(user("sv001").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/student/photo"));

        assertThat(faceProfileService.getActiveConsent(sv001.getId())).isPresent();

        // 3. Từ chối file giả mạo ảnh & ảnh kích thước quá nhỏ
        mockMvc.perform(multipart("/student/photo/upload")
                        .file(new MockMultipartFile("file", "fake.jpg", "image/jpeg", "not-an-image".getBytes()))
                        .with(user("sv001").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(flash().attributeExists("errorMsg"));

        mockMvc.perform(multipart("/student/photo/upload")
                        .file(new MockMultipartFile("file", "tiny.jpg", "image/jpeg", createSampleJpeg(100, 100)))
                        .with(user("sv001").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(flash().attributeExists("errorMsg"));

        // 4. Upload ảnh hợp lệ -> mã hóa AES-256-GCM trên đĩa, giải mã đúng khi chính chủ hoặc STAFF xem
        mockMvc.perform(multipart("/student/photo/upload")
                        .file(new MockMultipartFile("file", "card.jpg", "image/jpeg", validJpg))
                        .with(user("sv001").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMsg"));

        List<FaceProfile> profiles = faceProfileRepository.findByStudentIdOrderByCreatedAtDesc(sv001.getId());
        assertThat(profiles).hasSize(1);
        FaceProfile firstProfile = profiles.get(0);
        assertThat(firstProfile.getApprovalStatus()).isEqualTo(FaceApprovalStatus.PENDING);

        Path encryptedFile = Paths.get(firstProfile.getPhotoEncryptedPath());
        assertThat(Files.exists(encryptedFile)).isTrue();
        byte[] diskBytes = Files.readAllBytes(encryptedFile);
        assertThat(diskBytes).isNotEqualTo(validJpg); // Đảm bảo file trên đĩa đã mã hóa

        MvcResult ownImg = mockMvc.perform(get("/student/photo/image/" + firstProfile.getId())
                        .with(user("sv001").roles("STUDENT")))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andReturn();
        assertThat(ownImg.getResponse().getContentAsByteArray()).isEqualTo(validJpg);

        // Sinh viên khác không thể xem ảnh của sv001
        mockMvc.perform(get("/student/photo/image/" + firstProfile.getId())
                        .with(user("sv_other").roles("STUDENT")))
                .andExpect(status().isForbidden());

        // 5. Cán bộ từ chối lần 1 -> SV tải ảnh mới -> Cán bộ duyệt
        mockMvc.perform(post("/staff/photos/" + firstProfile.getId() + "/reject")
                        .param("reason", "Ảnh hơi mờ")
                        .with(user("staff01").roles("STAFF"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        FaceProfile rejected = faceProfileRepository.findById(firstProfile.getId()).orElseThrow();
        assertThat(rejected.getApprovalStatus()).isEqualTo(FaceApprovalStatus.REJECTED);
        assertThat(rejected.getRejectReason()).isEqualTo("Ảnh hơi mờ");

        mockMvc.perform(multipart("/student/photo/upload")
                        .file(new MockMultipartFile("file", "card2.jpg", "image/jpeg", validJpg))
                        .with(user("sv001").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        FaceProfile secondProfile = faceProfileRepository.findByStudentIdOrderByCreatedAtDesc(sv001.getId()).get(0);
        mockMvc.perform(post("/staff/photos/" + secondProfile.getId() + "/approve")
                        .with(user("staff01").roles("STAFF"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        FaceProfile approved = faceProfileRepository.findById(secondProfile.getId()).orElseThrow();
        assertThat(approved.getApprovalStatus()).isEqualTo(FaceApprovalStatus.APPROVED);
        assertThat(approved.isActive()).isTrue();

        // 6. Rút lại đồng ý -> vô hiệu hóa & xóa ngay file ảnh mã hóa trên đĩa
        Path approvedFile = Paths.get(approved.getPhotoEncryptedPath());
        assertThat(Files.exists(approvedFile)).isTrue();

        mockMvc.perform(post("/student/consent/revoke")
                        .with(user("sv001").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        assertThat(faceProfileService.getActiveConsent(sv001.getId())).isEmpty();
        assertThat(Files.exists(approvedFile)).isFalse();
        FaceProfile revokedProfile = faceProfileRepository.findById(secondProfile.getId()).orElseThrow();
        assertThat(revokedProfile.getApprovalStatus()).isEqualTo(FaceApprovalStatus.EXPIRED);
        assertThat(revokedProfile.isActive()).isFalse();

        // 7. Kiểm tra dọn dữ liệu quá hạn purgeAfter
        mockMvc.perform(post("/student/consent/agree")
                        .param("retentionDays", "30")
                        .with(user("sv001").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());
        mockMvc.perform(multipart("/student/photo/upload")
                        .file(new MockMultipartFile("file", "card3.jpg", "image/jpeg", validJpg))
                        .with(user("sv001").roles("STUDENT"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        FaceProfile expProfile = faceProfileRepository.findByStudentIdOrderByCreatedAtDesc(sv001.getId()).get(0);
        Path expFile = Paths.get(expProfile.getPhotoEncryptedPath());
        expProfile.setPurgeAfter(Instant.now().minusSeconds(60));
        faceProfileRepository.save(expProfile);

        mockMvc.perform(post("/staff/photos/purge-expired")
                        .with(user("staff01").roles("STAFF"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        assertThat(Files.exists(expFile)).isFalse();
        assertThat(faceProfileRepository.findById(expProfile.getId()).orElseThrow().getApprovalStatus())
                .isEqualTo(FaceApprovalStatus.EXPIRED);

        List<String> actions = auditLogRepository.findAll().stream().map(AuditLog::getAction).toList();
        assertThat(actions).contains(
                "PHOTO_UPLOAD_BLOCKED_NO_CONSENT",
                "FACE_CONSENT_AGREED",
                "UPLOAD_FACE_PHOTO",
                "REJECT_FACE_PHOTO",
                "APPROVE_FACE_PHOTO",
                "FACE_CONSENT_REVOKED",
                "PURGE_EXPIRED_FACE_DATA"
        );
    }

    @Test
    @WithMockUser(username = "sv001", roles = "STUDENT")
    void studentCannotAccessStaffPhotoReview() throws Exception {
        mockMvc.perform(get("/staff/photos"))
                .andExpect(status().isForbidden());
    }

    private byte[] createSampleJpeg(int width, int height) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.LIGHT_GRAY);
        g.fillRect(0, 0, width, height);
        g.setColor(new Color(220, 180, 150));
        g.fillOval(width / 4, height / 5, width / 2, height / 2);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }
}
