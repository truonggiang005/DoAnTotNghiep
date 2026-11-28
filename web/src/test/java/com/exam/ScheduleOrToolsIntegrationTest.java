package com.exam;

import com.exam.model.*;
import com.exam.repository.*;
import com.exam.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ScheduleOrToolsIntegrationTest {

    private static HttpServer mockSolverServer;

    @DynamicPropertySource
    static void registerDynamicProps(DynamicPropertyRegistry registry) throws IOException {
        mockSolverServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ObjectMapper mapper = new ObjectMapper();
        mockSolverServer.createContext("/schedule/solve", exchange -> {
            Map<?, ?> req = mapper.readValue(exchange.getRequestBody(), Map.class);
            List<Map<String, Object>> regs = (List<Map<String, Object>>) req.get("registrations");
            List<Map<String, Object>> shifts = (List<Map<String, Object>>) req.get("shifts");
            List<Map<String, Object>> rooms = (List<Map<String, Object>>) req.get("rooms");
            List<Map<String, Object>> proctors = (List<Map<String, Object>>) req.get("proctors");

            Map<String, Object> firstRoom = rooms.get(0);
            List<Map<String, Object>> ticketAssigns = new java.util.ArrayList<>();
            java.util.Set<Object> usedShifts = new java.util.HashSet<>();
            for (Map<String, Object> r : regs) {
                Map<String, Object> matchShift = shifts.stream()
                        .filter(s -> s.get("subject_id").equals(r.get("subject_id")))
                        .findFirst().orElseThrow();
                ticketAssigns.add(Map.of(
                        "registration_id", r.get("registration_id"),
                        "shift_id", matchShift.get("shift_id"),
                        "room_id", firstRoom.get("room_id")
                ));
                usedShifts.add(matchShift.get("shift_id"));
            }

            List<Map<String, Object>> proctorAssigns = new java.util.ArrayList<>();
            if (!proctors.isEmpty() && !usedShifts.isEmpty()) {
                Object shiftId = usedShifts.iterator().next();
                proctorAssigns.add(Map.of(
                        "proctor_id", proctors.get(0).get("proctor_id"),
                        "shift_id", shiftId,
                        "room_id", firstRoom.get("room_id"),
                        "role_in_room", "CHIEF"
                ));
            }

            byte[] resp = mapper.writeValueAsBytes(Map.of(
                    "status", "OPTIMAL",
                    "solve_time_ms", 18,
                    "ticket_assignments", ticketAssigns,
                    "unassigned_registration_ids", List.of(),
                    "proctor_assignments", proctorAssigns,
                    "understaffed_rooms", List.of()
            ));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        mockSolverServer.start();
        registry.add("app.face.base-url", () -> "http://127.0.0.1:" + mockSolverServer.getAddress().getPort());
    }

    @AfterAll
    static void stopServer() {
        if (mockSolverServer != null) {
            mockSolverServer.stop(0);
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private ExamDataService examDataService;
    @Autowired private ScheduleService scheduleService;
    @Autowired private TicketService ticketService;
    @Autowired private ProctorAssignmentRepository proctorAssignmentRepository;
    @Autowired private AuditLogRepository auditLogRepository;

    @Test
    void autoScheduleManualConflictValidationAndSubstituteSuggestion() throws Exception {
        User staff = userRepository.findByUsernameIgnoreCase("staff01").orElseThrow();
        Student s1 = examDataService.createStudent("SV_SCH1", "SV Lịch 1", "svsch1@exam.local",
                null, "D22", "CNTT", null, null, staff, null);
        Proctor p1 = examDataService.createProctor("GV_SCH1", "GV Lịch 1", "gvsch1@exam.local",
                null, "Khoa CNTT", 1, staff, null);
        Proctor p2 = examDataService.createProctor("GV_SCH2", "GV Lịch 2", "gvsch2@exam.local",
                null, "Khoa CNTT", 2, staff, null);

        Exam exam = examDataService.createExam("SCH-2026", "Kỳ thi Xếp lịch", "2026-1",
                LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 25), staff, null);
        Subject subj = examDataService.createSubject("SCH101", "Cấu trúc dữ liệu", 90, staff, null);
        ExamShift sh1 = examDataService.createShift(exam.getId(), subj.getId(), "SCH-CA1",
                LocalDate.of(2026, 12, 21), LocalTime.of(8, 0), LocalTime.of(9, 30), 30, 15, staff, null);
        ExamShift shOverlap = examDataService.createShift(exam.getId(), subj.getId(), "SCH-CA2",
                LocalDate.of(2026, 12, 21), LocalTime.of(8, 30), LocalTime.of(10, 0), 30, 15, staff, null);
        ExamShift shAfternoon = examDataService.createShift(exam.getId(), subj.getId(), "SCH-CA3",
                LocalDate.of(2026, 12, 21), LocalTime.of(13, 30), LocalTime.of(15, 0), 30, 15, staff, null);

        Room rm1 = examDataService.createRoom("SCH-P1", "Nhà C", 30, 2, staff, null);
        Room rm2 = examDataService.createRoom("SCH-P2", "Nhà C", 30, 2, staff, null);
        examDataService.registerStudent(exam.getId(), subj.getId(), s1.getStudentCode(), staff, null);

        // 1. Chạy tự động OR-Tools qua endpoint /staff/schedule/solve
        mockMvc.perform(post("/staff/schedule/solve")
                        .with(user("staff01").roles("STAFF"))
                        .with(csrf())
                        .param("examId", String.valueOf(exam.getId())))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("solveSummary"));

        List<ExamTicket> tickets = ticketService.listTickets(exam.getId());
        assertThat(tickets).hasSize(1);
        assertThat(tickets.get(0).getStudent().getStudentCode()).isEqualTo("SV_SCH1");

        // 2. Tạo thêm 2 room sessions để kiểm tra chống trùng giờ & quá giới hạn ca/ngày khi chỉnh tay
        ExamRoomSession rsOverlap = ticketService.ensureRoomSession(shOverlap.getId(), rm2.getId(), staff, null);
        ExamRoomSession rsAfternoon = ticketService.ensureRoomSession(shAfternoon.getId(), rm1.getId(), staff, null);
        ExamRoomSession rsMorning = tickets.get(0).getRoomSession();

        // Gán chỉnh tay p1 vào rsMorning (nếu chưa có) -> p1 maxShiftsPerDay=1
        if (proctorAssignmentRepository.findByRoomSessionIdAndProctorId(rsMorning.getId(), p1.getId()).isEmpty()) {
            scheduleService.manualAssignProctor(rsMorning.getId(), p1.getId(), ProctorRoleInRoom.ASSISTANT, staff, null);
        }

        // Chặn p1 vào ca trùng giờ shOverlap & chặn vượt quá 1 ca/ngày ở ca chiều shAfternoon
        assertThatThrownBy(() -> scheduleService.manualAssignProctor(rsOverlap.getId(), p1.getId(), ProctorRoleInRoom.CHIEF, staff, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scheduleService.manualAssignProctor(rsAfternoon.getId(), p1.getId(), ProctorRoleInRoom.CHIEF, staff, null))
                .isInstanceOf(IllegalArgumentException.class);

        // 3. Đề xuất người thay thế cho phân công của p1 -> phải gợi ý p2 (không gợi ý p1!)
        ProctorAssignment targetAssign = proctorAssignmentRepository
                .findByRoomSessionIdAndProctorId(rsMorning.getId(), p1.getId()).orElseThrow();
        List<ScheduleService.SubstituteCandidate> candidates = scheduleService.suggestSubstitutes(targetAssign.getId());
        assertThat(candidates).extracting(c -> c.proctor().getProctorCode()).contains(p2.getProctorCode());

        // Kiểm tra trang /staff/schedule render được bảng đề xuất
        mockMvc.perform(get("/staff/schedule")
                        .param("examId", String.valueOf(exam.getId()))
                        .param("suggestForId", String.valueOf(targetAssign.getId()))
                        .with(user("staff01").roles("STAFF")))
                .andExpect(status().isOk())
                .andExpect(view().name("staff/schedule"))
                .andExpect(model().attributeExists("candidates"));

        // 4. Thay thế p1 bằng p2 -> bản ghi cũ chuyển REPLACED, bản ghi mới là SUBSTITUTE
        mockMvc.perform(post("/staff/schedule/assignments/" + targetAssign.getId() + "/replace")
                        .with(user("staff01").roles("STAFF"))
                        .with(csrf())
                        .param("examId", String.valueOf(exam.getId()))
                        .param("substituteProctorId", String.valueOf(p2.getId()))
                        .param("reason", "Bận công tác đột xuất"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMsg"));

        ProctorAssignment replacedOld = proctorAssignmentRepository.findById(targetAssign.getId()).orElseThrow();
        assertThat(replacedOld.getCheckinStatus()).isEqualTo(ProctorCheckinStatus.REPLACED);
        assertThat(replacedOld.getReplacedByProctor().getId()).isEqualTo(p2.getId());

        ProctorAssignment newAssign = proctorAssignmentRepository
                .findByRoomSessionIdAndProctorId(rsMorning.getId(), p2.getId()).orElseThrow();
        assertThat(newAssign.getAssignmentSource()).isEqualTo(AssignmentSource.SUBSTITUTE);

        assertThat(auditLogRepository.findAll().stream().map(AuditLog::getAction).toList())
                .contains("AUTO_SCHEDULE_ORTOOLS", "REPLACE_PROCTOR");
    }
}
