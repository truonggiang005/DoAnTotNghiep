package com.exam.controller;

import com.exam.model.Exam;
import com.exam.model.ProctorRoleInRoom;
import com.exam.model.User;
import com.exam.service.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;

@Controller
@RequestMapping("/staff/schedule")
public class StaffScheduleController {

    private final AuthService authService;
    private final ExamDataService examDataService;
    private final TicketService ticketService;
    private final ScanStationService scanStationService;
    private final ScheduleService scheduleService;

    public StaffScheduleController(AuthService authService,
                                   ExamDataService examDataService,
                                   TicketService ticketService,
                                   ScanStationService scanStationService,
                                   ScheduleService scheduleService) {
        this.authService = authService;
        this.examDataService = examDataService;
        this.ticketService = ticketService;
        this.scanStationService = scanStationService;
        this.scheduleService = scheduleService;
    }

    @GetMapping
    public String schedulePage(@RequestParam(required = false) Long examId,
                               @RequestParam(required = false) Long suggestForId,
                               Authentication authentication,
                               Model model) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        List<Exam> exams = examDataService.listExams();
        Long selectedExamId = examId != null ? examId : (exams.isEmpty() ? null : exams.get(0).getId());

        model.addAttribute("currentUser", staff);
        model.addAttribute("exams", exams);
        model.addAttribute("selectedExamId", selectedExamId);
        model.addAttribute("roomSessions", selectedExamId == null ? List.of() : ticketService.listRoomSessions(selectedExamId));
        model.addAttribute("assignments", selectedExamId == null ? List.of() : scanStationService.listAssignmentsForExam(selectedExamId));
        model.addAttribute("proctors", examDataService.searchProctors(""));
        model.addAttribute("proctorRoles", ProctorRoleInRoom.values());
        model.addAttribute("registrations", selectedExamId == null ? List.of() : examDataService.listRegistrations(selectedExamId));
        model.addAttribute("tickets", selectedExamId == null ? List.of() : ticketService.listTickets(selectedExamId));

        if (suggestForId != null) {
            try {
                model.addAttribute("suggestForId", suggestForId);
                model.addAttribute("candidates", scheduleService.suggestSubstitutes(suggestForId));
            } catch (IllegalArgumentException ex) {
                model.addAttribute("errorMsg", ex.getMessage());
            }
        }
        return "staff/schedule";
    }

    @PostMapping("/solve")
    public String runOrTools(@RequestParam Long examId,
                             Authentication authentication,
                             HttpServletRequest request,
                             RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            ScheduleService.SolveSummary summary = scheduleService.autoScheduleAndAssign(examId, staff, request);
            ra.addFlashAttribute("solveSummary", summary);
            ra.addFlashAttribute("successMsg",
                    "OR-Tools (" + summary.solverStatus() + ", " + summary.solveTimeMs() + " ms): đã xếp "
                            + summary.scheduledTicketsCount() + " thí sinh và phân công "
                            + summary.assignedProctorsCount() + " lượt giám thị.");
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/schedule?examId=" + examId;
    }

    @PostMapping("/assignments/manual")
    public String manualAssign(@RequestParam Long examId,
                               @RequestParam Long roomSessionId,
                               @RequestParam Long proctorId,
                               @RequestParam(defaultValue = "CHIEF") ProctorRoleInRoom roleInRoom,
                               Authentication authentication,
                               HttpServletRequest request,
                               RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            scheduleService.manualAssignProctor(roomSessionId, proctorId, roleInRoom, staff, request);
            ra.addFlashAttribute("successMsg", "Đã phân công chỉnh tay giám thị.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/schedule?examId=" + examId;
    }

    @PostMapping("/assignments/{id}/remove")
    public String removeAssignment(@PathVariable Long id,
                                   @RequestParam Long examId,
                                   Authentication authentication,
                                   HttpServletRequest request,
                                   RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            scheduleService.removeAssignment(id, staff, request);
            ra.addFlashAttribute("successMsg", "Đã gỡ phân công giám thị.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/schedule?examId=" + examId;
    }

    @PostMapping("/assignments/{id}/replace")
    public String replaceAssignment(@PathVariable Long id,
                                    @RequestParam Long examId,
                                    @RequestParam Long substituteProctorId,
                                    @RequestParam(required = false) String reason,
                                    Authentication authentication,
                                    HttpServletRequest request,
                                    RedirectAttributes ra) {
        User staff = authService.findByUsernameOrThrow(authentication.getName());
        try {
            scheduleService.replaceProctor(id, substituteProctorId, reason, staff, request);
            ra.addFlashAttribute("successMsg", "Đã thay thế giám thị thành công.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/schedule?examId=" + examId;
    }
}
