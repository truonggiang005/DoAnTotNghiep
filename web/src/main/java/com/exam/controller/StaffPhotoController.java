package com.exam.controller;

import com.exam.config.AppProperties;
import com.exam.model.Student;
import com.exam.model.User;
import com.exam.service.AuditLogService;
import com.exam.service.AuthService;
import com.exam.service.FaceMatchingService;
import com.exam.service.FaceProfileService;
import com.exam.service.PythonFaceClient;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/staff")
public class StaffPhotoController {

    private final AuthService authService;
    private final FaceProfileService faceProfileService;
    private final FaceMatchingService faceMatchingService;
    private final PythonFaceClient pythonFaceClient;
    private final AuditLogService auditLogService;
    private final AppProperties appProperties;

    public StaffPhotoController(AuthService authService,
                                FaceProfileService faceProfileService,
                                FaceMatchingService faceMatchingService,
                                PythonFaceClient pythonFaceClient,
                                AuditLogService auditLogService,
                                AppProperties appProperties) {
        this.authService = authService;
        this.faceProfileService = faceProfileService;
        this.faceMatchingService = faceMatchingService;
        this.pythonFaceClient = pythonFaceClient;
        this.auditLogService = auditLogService;
        this.appProperties = appProperties;
    }

    @GetMapping("/photos")
    public String photosPage(@RequestParam(value = "status", defaultValue = "PENDING") String status,
                             Authentication authentication,
                             Model model) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        model.addAttribute("currentUser", staff);
        model.addAttribute("statusFilter", status.toUpperCase());
        model.addAttribute("profiles", faceProfileService.listProfilesForReview(status));
        return "staff/photos";
    }

    @GetMapping("/photos/{id}/image")
    public ResponseEntity<byte[]> viewPhoto(@PathVariable Long id) {
        try {
            FaceProfileService.DecryptedPhoto photo = faceProfileService.readDecryptedPhotoForStaff(id);
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.PRAGMA, "no-cache")
                    .contentType(MediaType.parseMediaType(photo.contentType()))
                    .body(photo.bytes());
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.notFound().build();
        }
    }

    @PostMapping("/photos/{id}/approve")
    public String approve(@PathVariable Long id,
                          @RequestParam(value = "status", defaultValue = "PENDING") String status,
                          Authentication authentication,
                          HttpServletRequest request,
                          RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            faceProfileService.approveProfile(id, staff, request);
            ra.addFlashAttribute("successMsg", "Đã duyệt ảnh thẻ #" + id);
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/photos?status=" + status;
    }

    @PostMapping("/photos/{id}/extract")
    public String extractEmbedding(@PathVariable Long id,
                                   @RequestParam(value = "status", defaultValue = "APPROVED") String status,
                                   Authentication authentication,
                                   HttpServletRequest request,
                                   RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            faceProfileService.extractEmbeddingForApprovedProfile(id, staff, request);
            ra.addFlashAttribute("successMsg", "Đã trích xuất & mã hóa đặc trưng khuôn mặt cho hồ sơ #" + id);
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/photos?status=" + status;
    }

    @PostMapping("/photos/{id}/reject")
    public String reject(@PathVariable Long id,
                         @RequestParam String reason,
                         @RequestParam(value = "status", defaultValue = "PENDING") String status,
                         Authentication authentication,
                         HttpServletRequest request,
                         RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            faceProfileService.rejectProfile(id, reason, staff, request);
            ra.addFlashAttribute("successMsg", "Đã từ chối ảnh thẻ #" + id);
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/photos?status=" + status;
    }

    @PostMapping("/photos/purge-expired")
    public String purgeExpired(Authentication authentication,
                               HttpServletRequest request,
                               RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        int purged = faceProfileService.purgeExpiredProfiles(staff, request);
        ra.addFlashAttribute("successMsg", "Đã dọn dẹp " + purged + " hồ sơ ảnh quá hạn lưu trữ.");
        return "redirect:/staff/photos";
    }

    @GetMapping("/face-matching")
    public String faceMatchingPage(Authentication authentication, Model model) {
        populateMatchingModel(authentication, model);
        return "staff/face-matching";
    }

    @PostMapping("/face-matching/test")
    public String testFaceMatch(@RequestParam Long studentId,
                                @RequestParam("file") MultipartFile file,
                                @RequestParam(defaultValue = "0") int retryCount,
                                Authentication authentication,
                                HttpServletRequest request,
                                Model model) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        populateMatchingModel(authentication, model);
        model.addAttribute("selectedStudentId", studentId);
        model.addAttribute("retryCount", retryCount);
        try {
            Student student = faceProfileService.getStudentByIdOrThrow(studentId);
            FaceMatchingService.MatchOutcome outcome = faceMatchingService.verifyStudentFace(
                    student, file.getBytes(), file.getOriginalFilename(), retryCount);
            model.addAttribute("outcome", outcome);
            auditLogService.record(staff, staff.getUsername(), "TEST_FACE_MATCH_1_TO_1",
                    "STUDENT", String.valueOf(studentId),
                    "Kiểm thử so khớp 1:1 SV " + student.getStudentCode() + ": " + outcome.decision()
                            + " (sim=" + outcome.similarity() + ")", request);
        } catch (Exception ex) {
            model.addAttribute("errorMsg", "Lỗi khi kiểm thử so khớp: " + ex.getMessage());
        }
        return "staff/face-matching";
    }

    private void populateMatchingModel(Authentication authentication, Model model) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        model.addAttribute("currentUser", staff);
        model.addAttribute("readyProfiles", faceProfileService.listApprovedProfilesWithEmbedding());
        model.addAttribute("thresholdGreen", appProperties.getFaceMatch().getThresholdGreen());
        model.addAttribute("thresholdYellow", appProperties.getFaceMatch().getThresholdYellow());
        model.addAttribute("thresholdLiveness", appProperties.getFaceMatch().getThresholdLiveness());
        model.addAttribute("requireLiveness", appProperties.getFaceMatch().isRequireLiveness());
        model.addAttribute("minPhotoQuality", appProperties.getFaceMatch().getMinPhotoQuality());
        model.addAttribute("faceHealth", pythonFaceClient.checkHealth());
    }
}
