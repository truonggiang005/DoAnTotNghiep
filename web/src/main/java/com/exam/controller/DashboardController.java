package com.exam.controller;

import com.exam.model.Proctor;
import com.exam.model.Student;
import com.exam.model.User;
import com.exam.service.AuditLogService;
import com.exam.service.AuthService;
import com.exam.service.ExamDataService;
import com.exam.service.FaceProfileService;
import com.exam.service.NotificationService;
import com.exam.service.PythonFaceClient;
import com.exam.service.ScanStationService;
import com.exam.service.TicketService;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public class DashboardController {

    private final AuthService authService;
    private final AuditLogService auditLogService;
    private final PythonFaceClient pythonFaceClient;
    private final ExamDataService examDataService;
    private final FaceProfileService faceProfileService;
    private final TicketService ticketService;
    private final ScanStationService scanStationService;
    private final NotificationService notificationService;

    public DashboardController(AuthService authService,
                               AuditLogService auditLogService,
                               PythonFaceClient pythonFaceClient,
                               ExamDataService examDataService,
                               FaceProfileService faceProfileService,
                               TicketService ticketService,
                               ScanStationService scanStationService,
                               NotificationService notificationService) {
        this.authService = authService;
        this.auditLogService = auditLogService;
        this.pythonFaceClient = pythonFaceClient;
        this.examDataService = examDataService;
        this.faceProfileService = faceProfileService;
        this.ticketService = ticketService;
        this.scanStationService = scanStationService;
        this.notificationService = notificationService;
    }

    @GetMapping("/staff/dashboard")
    public String staffDashboard(Authentication authentication, Model model) {
        User currentUser = authService.findByUsernameOrThrow(authentication.getName());
        model.addAttribute("currentUser", currentUser);
        model.addAttribute("faceHealth", pythonFaceClient.checkHealth());
        model.addAttribute("counts", examDataService.getDashboardCounts());
        model.addAttribute("pendingPhotosCount", faceProfileService.countPendingProfiles());
        model.addAttribute("unreadNotifications", notificationService.countUnread(currentUser.getId()));
        model.addAttribute("recentLogs", auditLogService.findRecentLogs(null, null));
        return "staff/dashboard";
    }

    @GetMapping("/staff/audit-logs")
    public String auditLogs(Authentication authentication,
                            @RequestParam(value = "action", required = false) String action,
                            @RequestParam(value = "username", required = false) String username,
                            Model model) {
        User currentUser = authService.findByUsernameOrThrow(authentication.getName());
        model.addAttribute("currentUser", currentUser);
        model.addAttribute("actionFilter", action == null ? "" : action);
        model.addAttribute("usernameFilter", username == null ? "" : username);
        model.addAttribute("logs", auditLogService.findRecentLogs(action, username));
        return "staff/audit-logs";
    }

    @GetMapping("/proctor/dashboard")
    public String proctorDashboard(Authentication authentication, Model model) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        model.addAttribute("currentUser", proctor.getUser());
        model.addAttribute("proctor", proctor);
        model.addAttribute("assignments", scanStationService.listProctorAssignments(proctor.getId()));
        model.addAttribute("unreadNotifications", notificationService.countUnread(proctor.getUser().getId()));
        return "proctor/dashboard";
    }

    @GetMapping("/student/dashboard")
    public String studentDashboard(Authentication authentication, Model model) {
        Student student = faceProfileService.getStudentByUsernameOrThrow(authentication.getName());
        model.addAttribute("currentUser", student.getUser());
        model.addAttribute("student", student);
        model.addAttribute("activeConsent", faceProfileService.getActiveConsent(student.getId()).orElse(null));
        model.addAttribute("activePhoto", faceProfileService.getActiveApprovedProfile(student.getId()).orElse(null));
        model.addAttribute("ticketCount", ticketService.listTicketsForStudent(student.getId()).stream()
                .filter(t -> !t.getStatus().isTerminalLocked()).count());
        model.addAttribute("unreadNotifications", notificationService.countUnread(student.getUser().getId()));
        return "student/dashboard";
    }
}
