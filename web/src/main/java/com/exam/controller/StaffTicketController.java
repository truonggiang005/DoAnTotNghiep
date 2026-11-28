package com.exam.controller;

import com.exam.model.Exam;
import com.exam.model.ProctorRoleInRoom;
import com.exam.model.User;
import com.exam.service.AuthService;
import com.exam.service.ExamDataService;
import com.exam.service.ScanStationService;
import com.exam.service.TicketService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;

@Controller
@RequestMapping("/staff/tickets")
public class StaffTicketController {

    private final AuthService authService;
    private final ExamDataService examDataService;
    private final TicketService ticketService;
    private final ScanStationService scanStationService;

    public StaffTicketController(AuthService authService,
                                 ExamDataService examDataService,
                                 TicketService ticketService,
                                 ScanStationService scanStationService) {
        this.authService = authService;
        this.examDataService = examDataService;
        this.ticketService = ticketService;
        this.scanStationService = scanStationService;
    }

    @GetMapping
    public String ticketsPage(@RequestParam(required = false) Long examId,
                              Authentication authentication,
                              Model model) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        List<Exam> exams = examDataService.listExams();
        Long selectedExamId = examId != null ? examId : (exams.isEmpty() ? null : exams.get(0).getId());

        model.addAttribute("currentUser", staff);
        model.addAttribute("exams", exams);
        model.addAttribute("selectedExamId", selectedExamId);
        model.addAttribute("rooms", examDataService.listRooms());
        model.addAttribute("proctors", examDataService.searchProctors(""));
        model.addAttribute("proctorRoles", ProctorRoleInRoom.values());
        model.addAttribute("shifts", selectedExamId == null ? List.of() : examDataService.listShifts(selectedExamId));
        model.addAttribute("registrations", selectedExamId == null ? List.of() : examDataService.listRegistrations(selectedExamId));
        model.addAttribute("roomSessions", ticketService.listRoomSessions(selectedExamId));
        model.addAttribute("assignments", scanStationService.listAssignmentsForExam(selectedExamId));
        model.addAttribute("tickets", ticketService.listTickets(selectedExamId));
        return "staff/tickets";
    }

    @PostMapping("/room-sessions/create")
    public String createRoomSession(@RequestParam Long examId,
                                    @RequestParam Long shiftId,
                                    @RequestParam Long roomId,
                                    Authentication authentication,
                                    HttpServletRequest request,
                                    RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            ticketService.ensureRoomSession(shiftId, roomId, staff, request);
            ra.addFlashAttribute("successMsg", "Đã tạo / mở phòng thi cho ca đã chọn.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/tickets?examId=" + examId;
    }

    @PostMapping("/issue")
    public String issueTicket(@RequestParam Long examId,
                              @RequestParam Long registrationId,
                              @RequestParam Long roomSessionId,
                              @RequestParam(required = false) String seatNumber,
                              Authentication authentication,
                              HttpServletRequest request,
                              RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            ticketService.issueTicket(registrationId, roomSessionId, seatNumber, staff, request);
            ra.addFlashAttribute("successMsg", "Đã phát hành vé QR ký số thành công.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/tickets?examId=" + examId;
    }

    @PostMapping("/{id}/reassign")
    public String reassignTicket(@PathVariable Long id,
                                 @RequestParam Long examId,
                                 @RequestParam Long newRoomSessionId,
                                 @RequestParam(required = false) String newSeatNumber,
                                 @RequestParam(required = false) String reason,
                                 Authentication authentication,
                                 HttpServletRequest request,
                                 RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            ticketService.reassignTicket(id, newRoomSessionId, newSeatNumber, reason, staff, request);
            ra.addFlashAttribute("successMsg", "Đã hủy vé cũ #" + id + " và cấp vé QR mới.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/tickets?examId=" + examId;
    }

    @PostMapping("/{id}/revoke")
    public String revokeTicket(@PathVariable Long id,
                               @RequestParam Long examId,
                               @RequestParam(required = false) String reason,
                               Authentication authentication,
                               HttpServletRequest request,
                               RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            ticketService.revokeTicket(id, reason, staff, request);
            ra.addFlashAttribute("successMsg", "Đã thu hồi vé #" + id);
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/tickets?examId=" + examId;
    }

    @PostMapping("/verify-preview")
    public String verifyPreview(@RequestParam(required = false) Long examId,
                                @RequestParam String qrPayload,
                                RedirectAttributes ra) {
        TicketService.QrVerificationResult res = ticketService.verifyQrPayload(qrPayload);
        if (res.valid()) {
            ra.addFlashAttribute("successMsg", "Kiểm tra QR: HỢP LỆ (" + res.ticket().getStudent().getStudentCode()
                    + " - Phòng " + res.ticket().getRoomSession().getRoom().getRoomCode() + ")");
        } else {
            ra.addFlashAttribute("errorMsg", "Kiểm tra QR [" + res.reasonCode() + "]: " + res.message());
        }
        return examId == null ? "redirect:/staff/tickets" : "redirect:/staff/tickets?examId=" + examId;
    }

    @PostMapping("/assignments/create")
    public String assignProctor(@RequestParam Long examId,
                                @RequestParam Long roomSessionId,
                                @RequestParam Long proctorId,
                                @RequestParam(defaultValue = "CHIEF") ProctorRoleInRoom roleInRoom,
                                Authentication authentication,
                                HttpServletRequest request,
                                RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            scanStationService.assignProctorManually(roomSessionId, proctorId, roleInRoom, staff, request);
            ra.addFlashAttribute("successMsg", "Đã phân công giám thị vào phòng thi.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/tickets?examId=" + examId;
    }
}
