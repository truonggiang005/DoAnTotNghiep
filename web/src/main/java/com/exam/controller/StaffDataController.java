package com.exam.controller;

import com.exam.model.ExamStatus;
import com.exam.model.User;
import com.exam.service.AuthService;
import com.exam.service.ExamDataService;
import com.exam.service.ExcelImportService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.time.LocalTime;

@Controller
@RequestMapping("/staff")
public class StaffDataController {

    private final AuthService authService;
    private final ExamDataService examDataService;
    private final ExcelImportService excelImportService;

    public StaffDataController(AuthService authService,
                               ExamDataService examDataService,
                               ExcelImportService excelImportService) {
        this.authService = authService;
        this.examDataService = examDataService;
        this.excelImportService = excelImportService;
    }

    // --- KỲ THI & MÔN THI ---

    @GetMapping("/exams")
    public String examsPage(Authentication authentication, Model model) {
        model.addAttribute("currentUser", currentUser(authentication));
        model.addAttribute("exams", examDataService.listExams());
        model.addAttribute("subjects", examDataService.listSubjects());
        model.addAttribute("examStatuses", ExamStatus.values());
        return "staff/exams";
    }

    @PostMapping("/exams/create")
    public String createExam(@RequestParam String examCode,
                             @RequestParam String name,
                             @RequestParam(required = false) String semester,
                             @RequestParam LocalDate startDate,
                             @RequestParam LocalDate endDate,
                             Authentication authentication,
                             HttpServletRequest request,
                             RedirectAttributes ra) {
        try {
            examDataService.createExam(examCode, name, semester, startDate, endDate, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã tạo kỳ thi " + examCode.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/exams";
    }

    @PostMapping("/exams/{id}/status")
    public String updateExamStatus(@PathVariable Long id,
                                   @RequestParam ExamStatus status,
                                   Authentication authentication,
                                   HttpServletRequest request,
                                   RedirectAttributes ra) {
        try {
            examDataService.updateExamStatus(id, status, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã cập nhật trạng thái kỳ thi.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/exams";
    }

    @PostMapping("/exams/{id}/delete")
    public String deleteExam(@PathVariable Long id,
                             Authentication authentication,
                             HttpServletRequest request,
                             RedirectAttributes ra) {
        try {
            examDataService.deleteExam(id, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã xóa kỳ thi.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/exams";
    }

    @PostMapping("/subjects/create")
    public String createSubject(@RequestParam String subjectCode,
                                @RequestParam String name,
                                @RequestParam int durationMinutes,
                                Authentication authentication,
                                HttpServletRequest request,
                                RedirectAttributes ra) {
        try {
            examDataService.createSubject(subjectCode, name, durationMinutes, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã thêm môn thi " + subjectCode.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/exams";
    }

    @PostMapping("/subjects/{id}/delete")
    public String deleteSubject(@PathVariable Long id,
                                Authentication authentication,
                                HttpServletRequest request,
                                RedirectAttributes ra) {
        try {
            examDataService.deleteSubject(id, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã xóa môn thi.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/exams";
    }

    // --- CHI TIẾT KỲ THI: CA THI & ĐĂNG KÝ ---

    @GetMapping("/exams/{id}")
    public String examDetail(@PathVariable Long id, Authentication authentication, Model model) {
        model.addAttribute("currentUser", currentUser(authentication));
        model.addAttribute("exam", examDataService.getExamOrThrow(id));
        model.addAttribute("subjects", examDataService.listSubjects());
        model.addAttribute("shifts", examDataService.listShifts(id));
        model.addAttribute("registrations", examDataService.listRegistrations(id));
        model.addAttribute("students", examDataService.searchStudents(""));
        return "staff/exam-detail";
    }

    @PostMapping("/exams/{id}/shifts/create")
    public String createShift(@PathVariable Long id,
                              @RequestParam Long subjectId,
                              @RequestParam String shiftCode,
                              @RequestParam LocalDate examDate,
                              @RequestParam LocalTime startTime,
                              @RequestParam LocalTime endTime,
                              @RequestParam(defaultValue = "30") int openBeforeMinutes,
                              @RequestParam(defaultValue = "15") int closeAfterMinutes,
                              Authentication authentication,
                              HttpServletRequest request,
                              RedirectAttributes ra) {
        try {
            examDataService.createShift(id, subjectId, shiftCode, examDate, startTime, endTime,
                    openBeforeMinutes, closeAfterMinutes, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã thêm ca thi " + shiftCode.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/exams/" + id;
    }

    @PostMapping("/exams/{examId}/shifts/{shiftId}/delete")
    public String deleteShift(@PathVariable Long examId,
                              @PathVariable Long shiftId,
                              Authentication authentication,
                              HttpServletRequest request,
                              RedirectAttributes ra) {
        try {
            examDataService.deleteShift(shiftId, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã xóa ca thi.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/exams/" + examId;
    }

    @PostMapping("/exams/{id}/registrations/create")
    public String createRegistration(@PathVariable Long id,
                                     @RequestParam Long subjectId,
                                     @RequestParam String studentCode,
                                     Authentication authentication,
                                     HttpServletRequest request,
                                     RedirectAttributes ra) {
        try {
            examDataService.registerStudent(id, subjectId, studentCode, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã đăng ký sinh viên " + studentCode.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/exams/" + id;
    }

    @PostMapping("/exams/{examId}/registrations/{regId}/delete")
    public String deleteRegistration(@PathVariable Long examId,
                                     @PathVariable Long regId,
                                     Authentication authentication,
                                     HttpServletRequest request,
                                     RedirectAttributes ra) {
        try {
            examDataService.deleteRegistration(regId, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã hủy đăng ký thi.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/exams/" + examId;
    }

    // --- PHÒNG THI ---

    @GetMapping("/rooms")
    public String roomsPage(Authentication authentication, Model model) {
        model.addAttribute("currentUser", currentUser(authentication));
        model.addAttribute("rooms", examDataService.listRooms());
        return "staff/rooms";
    }

    @PostMapping("/rooms/create")
    public String createRoom(@RequestParam String roomCode,
                             @RequestParam(required = false) String building,
                             @RequestParam int capacity,
                             @RequestParam(defaultValue = "2") int requiredProctors,
                             Authentication authentication,
                             HttpServletRequest request,
                             RedirectAttributes ra) {
        try {
            examDataService.createRoom(roomCode, building, capacity, requiredProctors, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã thêm phòng " + roomCode.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/rooms";
    }

    @PostMapping("/rooms/{id}/toggle")
    public String toggleRoom(@PathVariable Long id,
                             Authentication authentication,
                             HttpServletRequest request,
                             RedirectAttributes ra) {
        try {
            examDataService.toggleRoomActive(id, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã cập nhật trạng thái phòng.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/rooms";
    }

    // --- SINH VIÊN ---

    @GetMapping("/students")
    public String studentsPage(@RequestParam(value = "q", required = false) String keyword,
                               Authentication authentication,
                               Model model) {
        model.addAttribute("currentUser", currentUser(authentication));
        model.addAttribute("keyword", keyword == null ? "" : keyword);
        model.addAttribute("students", examDataService.searchStudents(keyword));
        return "staff/students";
    }

    @PostMapping("/students/create")
    public String createStudent(@RequestParam String studentCode,
                                @RequestParam String fullName,
                                @RequestParam String email,
                                @RequestParam(required = false) String phone,
                                @RequestParam(required = false) String className,
                                @RequestParam(required = false) String faculty,
                                @RequestParam(required = false) LocalDate dob,
                                @RequestParam(required = false) String idCardNumber,
                                Authentication authentication,
                                HttpServletRequest request,
                                RedirectAttributes ra) {
        try {
            examDataService.createStudent(studentCode, fullName, email, phone, className, faculty, dob,
                    idCardNumber, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã thêm sinh viên " + studentCode.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/students";
    }

    @PostMapping("/students/{id}/toggle-bypass")
    public String toggleStudentBypass(@PathVariable Long id,
                                      Authentication authentication,
                                      HttpServletRequest request,
                                      RedirectAttributes ra) {
        try {
            examDataService.toggleStudentNoFaceBypass(id, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã cập nhật cờ lối không dùng mặt cho sinh viên.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/students";
    }

    // --- GIÁM THỊ ---

    @GetMapping("/proctors")
    public String proctorsPage(@RequestParam(value = "q", required = false) String keyword,
                               Authentication authentication,
                               Model model) {
        model.addAttribute("currentUser", currentUser(authentication));
        model.addAttribute("keyword", keyword == null ? "" : keyword);
        model.addAttribute("proctors", examDataService.searchProctors(keyword));
        return "staff/proctors";
    }

    @PostMapping("/proctors/create")
    public String createProctor(@RequestParam String proctorCode,
                                @RequestParam String fullName,
                                @RequestParam String email,
                                @RequestParam(required = false) String phone,
                                @RequestParam(required = false) String department,
                                @RequestParam(defaultValue = "2") int maxShiftsPerDay,
                                Authentication authentication,
                                HttpServletRequest request,
                                RedirectAttributes ra) {
        try {
            examDataService.createProctor(proctorCode, fullName, email, phone, department, maxShiftsPerDay,
                    currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã thêm giám thị " + proctorCode.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/proctors";
    }

    @PostMapping("/proctors/{id}/toggle")
    public String toggleProctor(@PathVariable Long id,
                                Authentication authentication,
                                HttpServletRequest request,
                                RedirectAttributes ra) {
        try {
            examDataService.toggleProctorActive(id, currentUser(authentication), request);
            ra.addFlashAttribute("successMsg", "Đã cập nhật trạng thái giám thị.");
        } catch (IllegalArgumentException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/staff/proctors";
    }

    // --- NHẬP EXCEL ---

    @GetMapping("/import")
    public String importPage(Authentication authentication, Model model) {
        model.addAttribute("currentUser", currentUser(authentication));
        model.addAttribute("importTypes", ExcelImportService.ImportType.values());
        return "staff/import";
    }

    @GetMapping("/import/template")
    public ResponseEntity<byte[]> downloadTemplate(@RequestParam ExcelImportService.ImportType type) {
        byte[] bytes = excelImportService.generateTemplate(type);
        String filename = "mau_" + type.name().toLowerCase() + ".xlsx";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + filename)
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(bytes);
    }

    @PostMapping("/import/upload")
    public String uploadExcel(@RequestParam ExcelImportService.ImportType type,
                              @RequestParam("file") MultipartFile file,
                              Authentication authentication,
                              HttpServletRequest request,
                              Model model) {
        User actor = currentUser(authentication);
        model.addAttribute("currentUser", actor);
        model.addAttribute("importTypes", ExcelImportService.ImportType.values());
        try {
            ExcelImportService.ImportReport report = excelImportService.importExcel(type, file, actor, request);
            model.addAttribute("report", report);
        } catch (IllegalArgumentException ex) {
            model.addAttribute("errorMsg", ex.getMessage());
        }
        return "staff/import";
    }

    private User currentUser(Authentication authentication) {
        return authService.findByUsernameOrThrow(authentication.getName());
    }
}
