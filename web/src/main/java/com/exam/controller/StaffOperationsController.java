package com.exam.controller;

import com.exam.model.Exam;
import com.exam.model.Incident;
import com.exam.model.User;
import com.exam.service.AuthService;
import com.exam.service.ExamDataService;
import com.exam.service.NotificationService;
import com.exam.service.OperationsService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@Controller
@RequestMapping("/staff")
public class StaffOperationsController {

    public record IncidentItem(
            Long id,
            String roomCode,
            String shiftCode,
            String incidentTypeDisplay,
            String severity,
            String studentCode,
            String description,
            String actionTaken,
            String createdAt
    ) {
    }

    private final AuthService authService;
    private final ExamDataService examDataService;
    private final OperationsService operationsService;
    private final NotificationService notificationService;

    public StaffOperationsController(AuthService authService,
                                     ExamDataService examDataService,
                                     OperationsService operationsService,
                                     NotificationService notificationService) {
        this.authService = authService;
        this.examDataService = examDataService;
        this.operationsService = operationsService;
        this.notificationService = notificationService;
    }

    @GetMapping("/monitor")
    public String monitorPage(@RequestParam(required = false) Long examId,
                              Authentication authentication,
                              Model model) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        List<Exam> exams = examDataService.listExams();
        Long selectedExamId = examId != null ? examId : (exams.isEmpty() ? null : exams.get(0).getId());

        model.addAttribute("currentUser", staff);
        model.addAttribute("exams", exams);
        model.addAttribute("selectedExamId", selectedExamId);
        model.addAttribute("monitorRows", operationsService.listMonitorRows(selectedExamId));
        model.addAttribute("incidents", operationsService.listIncidents(selectedExamId));
        model.addAttribute("unreadNotifications", notificationService.countUnread(staff.getId()));
        return "staff/monitor";
    }

    @GetMapping("/monitor/data")
    @ResponseBody
    public Map<String, Object> monitorData(@RequestParam(required = false) Long examId) {
        List<OperationsService.MonitorRow> rows = operationsService.listMonitorRows(examId);
        List<IncidentItem> incidents = operationsService.listIncidents(examId).stream()
                .limit(25)
                .map(this::toIncidentItem)
                .toList();
        return Map.of("rows", rows, "incidents", incidents);
    }

    @GetMapping("/reports")
    public String reportsPage(@RequestParam(required = false) Long examId,
                              Authentication authentication,
                              Model model) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        List<Exam> exams = examDataService.listExams();
        Long selectedExamId = examId != null ? examId : (exams.isEmpty() ? null : exams.get(0).getId());

        model.addAttribute("currentUser", staff);
        model.addAttribute("exams", exams);
        model.addAttribute("selectedExamId", selectedExamId);
        model.addAttribute("reports", operationsService.listSavedReports(selectedExamId));
        model.addAttribute("monitorRows", operationsService.listMonitorRows(selectedExamId));
        model.addAttribute("unreadNotifications", notificationService.countUnread(staff.getId()));
        return "staff/reports";
    }

    @PostMapping("/reports/{reportId}/lock")
    public String lockReport(@PathVariable Long reportId,
                             @RequestParam(required = false) Long examId,
                             Authentication authentication,
                             HttpServletRequest request,
                             RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            operationsService.lockRoomReport(reportId, staff, request);
            ra.addFlashAttribute("successMsg", "Đã chốt biên bản phòng thi #" + reportId + ".");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return examId == null ? "redirect:/staff/reports" : "redirect:/staff/reports?examId=" + examId;
    }

    @GetMapping("/reports/export.csv")
    public ResponseEntity<byte[]> exportCsv(@RequestParam(required = false) Long examId) {
        byte[] csvBytes = operationsService.exportReportsCsv(examId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("bien_ban_phong_thi.csv").build().toString())
                .body(csvBytes);
    }

    private IncidentItem toIncidentItem(Incident i) {
        return new IncidentItem(
                i.getId(),
                i.getRoomSession().getRoom().getRoomCode(),
                i.getRoomSession().getShift().getShiftCode(),
                i.getIncidentType().getDisplayName(),
                i.getSeverity().name(),
                i.getTicket() == null ? "-" : i.getTicket().getStudent().getStudentCode(),
                i.getDescription(),
                i.getActionTaken() == null ? "" : i.getActionTaken(),
                i.getCreatedAt() == null ? "" : i.getCreatedAt().toString()
        );
    }
}
