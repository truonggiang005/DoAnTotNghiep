package com.exam.controller;

import com.exam.config.AppProperties;
import com.exam.model.ExamTicket;
import com.exam.model.Student;
import com.exam.service.FaceProfileService;
import com.exam.service.TicketService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/student")
public class StudentController {

    private final FaceProfileService faceProfileService;
    private final TicketService ticketService;
    private final AppProperties appProperties;

    public StudentController(FaceProfileService faceProfileService,
                             TicketService ticketService,
                             AppProperties appProperties) {
        this.faceProfileService = faceProfileService;
        this.ticketService = ticketService;
        this.appProperties = appProperties;
    }

    @GetMapping("/consent")
    public String consentPage(Authentication authentication, Model model) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        model.addAttribute("currentUser", student.getUser());
        model.addAttribute("student", student);
        model.addAttribute("activeConsent", faceProfileService.getActiveConsent(student.getId()).orElse(null));
        model.addAttribute("latestConsent", faceProfileService.getLatestConsent(student.getId()).orElse(null));
        model.addAttribute("defaultRetentionDays", appProperties.getPrivacy().getDefaultRetentionDays());
        model.addAttribute("maxRetentionDays", appProperties.getPrivacy().getMaxRetentionDays());
        model.addAttribute("consentVersion", appProperties.getPrivacy().getConsentVersion());
        return "student/consent";
    }

    @PostMapping("/consent/agree")
    public String agreeConsent(@RequestParam(defaultValue = "180") int retentionDays,
                               Authentication authentication,
                               HttpServletRequest request,
                               RedirectAttributes ra) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        try {
            faceProfileService.grantConsent(student, retentionDays, request);
            ra.addFlashAttribute("successMsg", "Đã ghi nhận đồng ý dùng dữ liệu khuôn mặt. Bạn có thể tải ảnh thẻ.");
            return "redirect:/student/photo";
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
            return "redirect:/student/consent";
        }
    }

    @PostMapping("/consent/revoke")
    public String revokeConsent(Authentication authentication,
                                HttpServletRequest request,
                                RedirectAttributes ra) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        faceProfileService.revokeConsent(student, request);
        ra.addFlashAttribute("successMsg", "Đã rút lại đồng ý và xóa toàn bộ dữ liệu ảnh khuôn mặt.");
        return "redirect:/student/consent";
    }

    @GetMapping("/photo")
    public String photoPage(Authentication authentication, Model model) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        model.addAttribute("currentUser", student.getUser());
        model.addAttribute("student", student);
        model.addAttribute("activeConsent", faceProfileService.getActiveConsent(student.getId()).orElse(null));
        model.addAttribute("profiles", faceProfileService.listStudentProfiles(student.getId()));
        return "student/photo";
    }

    @PostMapping("/photo/upload")
    public String uploadPhoto(@RequestParam("file") MultipartFile file,
                              Authentication authentication,
                              HttpServletRequest request,
                              RedirectAttributes ra) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        try {
            faceProfileService.uploadStudentPhoto(student, file, request);
            ra.addFlashAttribute("successMsg", "Đã tải lên và mã hóa ảnh thẻ. Hồ sơ đang chờ cán bộ khảo thí duyệt.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/student/photo";
    }

    @GetMapping("/photo/image/{id}")
    public ResponseEntity<byte[]> viewOwnPhoto(@PathVariable Long id, Authentication authentication) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        try {
            FaceProfileService.DecryptedPhoto photo = faceProfileService.readDecryptedPhotoForStudent(id, student);
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.PRAGMA, "no-cache")
                    .contentType(MediaType.parseMediaType(photo.contentType()))
                    .body(photo.bytes());
        } catch (SecurityException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.notFound().build();
        }
    }

    @GetMapping("/schedule")
    public String scheduleAndTickets(Authentication authentication, Model model) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        var tickets = ticketService.listTicketsForStudent(student.getId());
        var payloads = new java.util.HashMap<Long, String>();
        for (ExamTicket t : tickets) {
            payloads.put(t.getId(), ticketService.buildQrPayload(t));
        }
        model.addAttribute("currentUser", student.getUser());
        model.addAttribute("student", student);
        model.addAttribute("tickets", tickets);
        model.addAttribute("qrPayloads", payloads);
        return "student/schedule";
    }

    @GetMapping("/tickets/{id}/qr.png")
    public ResponseEntity<byte[]> ticketQrPng(@PathVariable Long id, Authentication authentication) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        try {
            ExamTicket ticket = ticketService.getTicketForStudentOrThrow(id, student);
            if (ticket.getStatus().isTerminalLocked()) {
                return ResponseEntity.status(HttpStatus.GONE).build();
            }
            byte[] png = ticketService.renderQrPng(ticket, 260);
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.PRAGMA, "no-cache")
                    .contentType(MediaType.IMAGE_PNG)
                    .body(png);
        } catch (SecurityException ex) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.notFound().build();
        }
    }
}
