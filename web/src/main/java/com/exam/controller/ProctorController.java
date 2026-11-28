package com.exam.controller;

import com.exam.model.ExamRoomSession;
import com.exam.model.IncidentSeverity;
import com.exam.model.IncidentType;
import com.exam.model.Proctor;
import com.exam.model.RecheckStatus;
import com.exam.model.RoomReport;
import com.exam.model.StationStatus;
import com.exam.service.FaceProfileService;
import com.exam.service.NotificationService;
import com.exam.service.OperationsService;
import com.exam.service.ScanStationService;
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
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/proctor")
public class ProctorController {

    private final ScanStationService scanStationService;
    private final OperationsService operationsService;
    private final NotificationService notificationService;

    public ProctorController(ScanStationService scanStationService,
                             OperationsService operationsService,
                             NotificationService notificationService) {
        this.scanStationService = scanStationService;
        this.operationsService = operationsService;
        this.notificationService = notificationService;
    }

    @GetMapping("/sessions")
    public String sessionsPage(Authentication authentication, Model model) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        model.addAttribute("currentUser", proctor.getUser());
        model.addAttribute("proctor", proctor);
        model.addAttribute("assignments", scanStationService.listProctorAssignments(proctor.getId()));
        return "proctor/sessions";
    }

    @PostMapping("/sessions/{roomSessionId}/checkin")
    public String checkIn(@PathVariable Long roomSessionId,
                          Authentication authentication,
                          HttpServletRequest request,
                          RedirectAttributes ra) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            scanStationService.proctorCheckIn(roomSessionId, proctor, request);
            ra.addFlashAttribute("successMsg", "Đã check-in ca thi thành công.");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/proctor/sessions";
    }

    @PostMapping("/sessions/{roomSessionId}/open-station")
    public String openStation(@PathVariable Long roomSessionId,
                              Authentication authentication,
                              HttpServletRequest request,
                              RedirectAttributes ra) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            scanStationService.updateStationStatus(roomSessionId, proctor, StationStatus.OPEN, request);
            return "redirect:/proctor/sessions/" + roomSessionId + "/station";
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
            return "redirect:/proctor/sessions";
        }
    }

    @PostMapping("/sessions/{roomSessionId}/pause-station")
    public String pauseStation(@PathVariable Long roomSessionId,
                               Authentication authentication,
                               HttpServletRequest request,
                               RedirectAttributes ra) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            scanStationService.updateStationStatus(roomSessionId, proctor, StationStatus.PAUSED, request);
            ra.addFlashAttribute("successMsg", "Đã tạm dừng trạm quét.");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/proctor/sessions/" + roomSessionId + "/station";
    }

    @PostMapping("/sessions/{roomSessionId}/close-station")
    public String closeStation(@PathVariable Long roomSessionId,
                               Authentication authentication,
                               HttpServletRequest request,
                               RedirectAttributes ra) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            scanStationService.updateStationStatus(roomSessionId, proctor, StationStatus.CLOSED, request);
            ra.addFlashAttribute("successMsg", "Đã đóng trạm quét phòng thi.");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/proctor/sessions";
    }

    @GetMapping("/sessions/{roomSessionId}/station")
    public String stationPage(@PathVariable Long roomSessionId,
                              Authentication authentication,
                              Model model,
                              RedirectAttributes ra) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            ExamRoomSession session = scanStationService.getAuthorizedStationSession(roomSessionId, proctor);
            model.addAttribute("currentUser", proctor.getUser());
            model.addAttribute("proctor", proctor);
            model.addAttribute("roomSession", session);
            model.addAttribute("tickets", scanStationService.listRoomTickets(roomSessionId));
            model.addAttribute("incidents", scanStationService.listRoomIncidents(roomSessionId));
            return "proctor/station";
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
            return "redirect:/proctor/sessions";
        }
    }

    @GetMapping("/sessions/{roomSessionId}/tickets/{ticketId}/student-photo")
    public ResponseEntity<byte[]> studentPhotoForRedCase(@PathVariable Long roomSessionId,
                                                         @PathVariable Long ticketId,
                                                         Authentication authentication) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            FaceProfileService.DecryptedPhoto photo =
                    scanStationService.readStudentPhotoForProctor(roomSessionId, ticketId, proctor);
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

    @GetMapping("/sessions/{roomSessionId}/recheck")
    public String recheckPage(@PathVariable Long roomSessionId,
                              Authentication authentication,
                              Model model,
                              RedirectAttributes ra) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            ExamRoomSession session = scanStationService.getAuthorizedStationSession(roomSessionId, proctor);
            model.addAttribute("currentUser", proctor.getUser());
            model.addAttribute("proctor", proctor);
            model.addAttribute("roomSession", session);
            model.addAttribute("recheckTasks", operationsService.listRoomRechecks(roomSessionId));
            model.addAttribute("eligibleTickets", operationsService.listRecheckEligibleTickets(roomSessionId));
            model.addAttribute("tickets", scanStationService.listRoomTickets(roomSessionId));
            model.addAttribute("incidents", scanStationService.listRoomIncidents(roomSessionId));
            model.addAttribute("incidentTypes", IncidentType.values());
            model.addAttribute("severities", IncidentSeverity.values());
            model.addAttribute("unreadNotifications", notificationService.countUnread(proctor.getUser().getId()));
            return "proctor/recheck";
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
            return "redirect:/proctor/sessions";
        }
    }

    @PostMapping("/sessions/{roomSessionId}/recheck/random")
    public String createRandomRecheck(@PathVariable Long roomSessionId,
                                      @RequestParam(defaultValue = "2") int count,
                                      Authentication authentication,
                                      HttpServletRequest request,
                                      RedirectAttributes ra) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            int created = operationsService.generateRandomRechecks(roomSessionId, count, proctor, request).size();
            ra.addFlashAttribute("successMsg", "Đã chọn ngẫu nhiên " + created + " thí sinh để quét lại (không dùng QR).");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/proctor/sessions/" + roomSessionId + "/recheck";
    }

    @PostMapping("/sessions/{roomSessionId}/recheck/suspicious")
    public String createSuspiciousRecheck(@PathVariable Long roomSessionId,
                                          @RequestParam Long ticketId,
                                          @RequestParam String reason,
                                          Authentication authentication,
                                          HttpServletRequest request,
                                          RedirectAttributes ra) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            operationsService.flagSuspiciousRecheck(roomSessionId, ticketId, reason, proctor, request);
            ra.addFlashAttribute("successMsg", "Đã tạo yêu cầu quét lại ca đáng ngờ (không cần QR).");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/proctor/sessions/" + roomSessionId + "/recheck";
    }

    @PostMapping("/sessions/{roomSessionId}/recheck/{taskId}/skip")
    public String skipRecheckTask(@PathVariable Long roomSessionId,
                                  @PathVariable Long taskId,
                                  @RequestParam(required = false) String reason,
                                  Authentication authentication,
                                  HttpServletRequest request,
                                  RedirectAttributes ra) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            operationsService.skipRecheck(roomSessionId, taskId, reason, proctor, request);
            ra.addFlashAttribute("successMsg", "Đã bỏ qua lượt quét lại #" + taskId + ".");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/proctor/sessions/" + roomSessionId + "/recheck";
    }

    @PostMapping("/sessions/{roomSessionId}/incidents")
    public String reportIncident(@PathVariable Long roomSessionId,
                                 @RequestParam(required = false) Long ticketId,
                                 @RequestParam IncidentType incidentType,
                                 @RequestParam IncidentSeverity severity,
                                 @RequestParam String description,
                                 @RequestParam(required = false) String actionTaken,
                                 @RequestParam(defaultValue = "recheck") String back,
                                 Authentication authentication,
                                 HttpServletRequest request,
                                 RedirectAttributes ra) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            operationsService.reportManualIncident(roomSessionId, ticketId, incidentType, severity,
                    description, actionTaken, proctor, request);
            ra.addFlashAttribute("successMsg", "Đã ghi nhận sự cố phòng thi.");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "report".equalsIgnoreCase(back)
                ? "redirect:/proctor/sessions/" + roomSessionId + "/report"
                : "redirect:/proctor/sessions/" + roomSessionId + "/recheck";
    }

    @GetMapping("/sessions/{roomSessionId}/report")
    public String roomReportPage(@PathVariable Long roomSessionId,
                                 Authentication authentication,
                                 Model model,
                                 RedirectAttributes ra) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            RoomReport report = operationsService.previewRoomReport(roomSessionId, proctor);
            model.addAttribute("currentUser", proctor.getUser());
            model.addAttribute("proctor", proctor);
            model.addAttribute("report", report);
            model.addAttribute("roomSession", report.getRoomSession());
            model.addAttribute("tickets", scanStationService.listRoomTickets(roomSessionId));
            model.addAttribute("incidents", scanStationService.listRoomIncidents(roomSessionId));
            model.addAttribute("recheckTasks", operationsService.listRoomRechecks(roomSessionId));
            model.addAttribute("incidentTypes", IncidentType.values());
            model.addAttribute("severities", IncidentSeverity.values());
            model.addAttribute("unreadNotifications", notificationService.countUnread(proctor.getUser().getId()));
            return "proctor/report";
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
            return "redirect:/proctor/sessions";
        }
    }

    @PostMapping("/sessions/{roomSessionId}/report/confirm")
    public String confirmRoomReport(@PathVariable Long roomSessionId,
                                    @RequestParam(required = false) String summaryNote,
                                    Authentication authentication,
                                    HttpServletRequest request,
                                    RedirectAttributes ra) {
        Proctor proctor = scanStationService.getProctorByUsernameOrThrow(authentication.getName());
        try {
            operationsService.confirmRoomReport(roomSessionId, summaryNote, proctor, request);
            ra.addFlashAttribute("successMsg", "Đã xác nhận biên bản phòng thi.");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/proctor/sessions/" + roomSessionId + "/report";
    }
}
