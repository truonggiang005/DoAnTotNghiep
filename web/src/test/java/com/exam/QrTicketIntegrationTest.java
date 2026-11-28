package com.exam;

import com.exam.model.*;
import com.exam.repository.*;
import com.exam.service.ExamDataService;
import com.exam.service.TicketService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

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
class QrTicketIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private StudentRepository studentRepository;

    @Autowired
    private ExamDataService examDataService;

    @Autowired
    private TicketService ticketService;

    @Autowired
    private ExamTicketRepository examTicketRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Test
    void signedQrTicketLifecycleTimeWindowAndReassignRevokesOldTicket() throws Exception {
        User staff = userRepository.findByUsernameIgnoreCase("staff01").orElseThrow();
        Student sv001 = studentRepository.findByUserUsernameIgnoreCase("sv001").orElseThrow();
        if (!studentRepository.existsByStudentCodeIgnoreCase("SV_QR_OTHER")) {
            examDataService.createStudent("SV_QR_OTHER", "SV Khác", "svqrother@exam.local",
                    "0908000888", "D22", "CNTT", null, null, staff, null);
        }

        Exam exam = examDataService.createExam("QR-2026", "Kỳ thi kiểm thử QR", "2026-1",
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 10), staff, null);
        Subject subject = examDataService.createSubject("QR101", "Lập trình an toàn", 90, staff, null);
        ExamShift shift1 = examDataService.createShift(exam.getId(), subject.getId(), "QR-CA1",
                LocalDate.of(2026, 12, 5), LocalTime.of(8, 0), LocalTime.of(9, 30), 30, 15, staff, null);
        ExamShift shift2 = examDataService.createShift(exam.getId(), subject.getId(), "QR-CA2",
                LocalDate.of(2026, 12, 6), LocalTime.of(13, 30), LocalTime.of(15, 0), 30, 15, staff, null);

        Room room1 = examDataService.createRoom("QR-P1", "Nhà A", 30, 2, staff, null);
        Room room2 = examDataService.createRoom("QR-P2", "Nhà B", 30, 2, staff, null);
        ExamRoomSession rs1 = ticketService.ensureRoomSession(shift1.getId(), room1.getId(), staff, null);
        ExamRoomSession rs2 = ticketService.ensureRoomSession(shift2.getId(), room2.getId(), staff, null);

        ExamRegistration reg = examDataService.registerStudent(exam.getId(), subject.getId(), sv001.getStudentCode(), staff, null);

        // 1. Cấp vé QR ký số qua controller
        mockMvc.perform(post("/staff/tickets/issue")
                        .with(user("staff01").roles("STAFF"))
                        .with(csrf())
                        .param("examId", String.valueOf(exam.getId()))
                        .param("registrationId", String.valueOf(reg.getId()))
                        .param("roomSessionId", String.valueOf(rs1.getId()))
                        .param("seatNumber", "S01"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMsg"));

        ExamTicket ticket1 = ticketService.listTicketsForStudent(sv001.getId()).stream()
                .filter(t -> t.getRegistration().getId().equals(reg.getId()))
                .findFirst()
                .orElseThrow();

        String qrPayload = ticketService.buildQrPayload(ticket1);
        assertThat(qrPayload).startsWith("EX1|" + ticket1.getTicketUuid() + "|");
        // Đảm bảo QR không chứa thông tin nhạy cảm hay tên/MSSV/ảnh
        assertThat(qrPayload).doesNotContain(sv001.getStudentCode());
        assertThat(qrPayload).doesNotContain(sv001.getUser().getFullName());

        // 2. Không được cấp vé thứ 2 cho cùng ca/đăng ký khi vé cũ đang hiệu lực
        assertThatThrownBy(() -> ticketService.issueTicket(reg.getId(), rs1.getId(), "S02", staff, null))
                .isInstanceOf(IllegalArgumentException.class);

        // 3. Sinh viên xem ảnh PNG vé QR của mình, sinh viên khác bị 403
        MvcResult pngResult = mockMvc.perform(get("/student/tickets/" + ticket1.getId() + "/qr.png")
                        .with(user("sv001").roles("STUDENT")))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andReturn();
        byte[] pngBytes = pngResult.getResponse().getContentAsByteArray();
        assertThat(pngBytes).hasSizeGreaterThan(100);
        assertThat(pngBytes[0]).isEqualTo((byte) 0x89);
        assertThat(pngBytes[1]).isEqualTo((byte) 'P');

        mockMvc.perform(get("/student/tickets/" + ticket1.getId() + "/qr.png")
                        .with(user("sv_qr_other").roles("STUDENT")))
                .andExpect(status().isForbidden());

        // 4. Kiểm tra chữ ký số & giả mạo QR
        String tampered = qrPayload.substring(0, qrPayload.length() - 2) + "ff";
        assertThat(ticketService.verifyQrPayload(tampered, LocalDateTime.of(2026, 12, 5, 8, 5)).reasonCode())
                .isEqualTo("INVALID_SIGNATURE");

        // 5. Kiểm tra hiệu lực theo ngày và khung giờ ca (mở trước 30p từ 07:30 đến 09:30)
        assertThat(ticketService.verifyQrPayload(qrPayload, LocalDateTime.of(2026, 12, 5, 7, 15)).reasonCode())
                .isEqualTo("OUTSIDE_SHIFT_WINDOW");
        assertThat(ticketService.verifyQrPayload(qrPayload, LocalDateTime.of(2026, 12, 5, 7, 45)).valid())
                .isTrue();
        assertThat(ticketService.verifyQrPayload(qrPayload, LocalDateTime.of(2026, 12, 5, 9, 45)).reasonCode())
                .isEqualTo("OUTSIDE_SHIFT_WINDOW");
        assertThat(ticketService.verifyQrPayload(qrPayload, LocalDateTime.of(2026, 12, 6, 8, 15)).reasonCode())
                .isEqualTo("OUTSIDE_SHIFT_WINDOW");

        // 6. Đổi phòng / ca -> hủy vé cũ, cấp vé mới
        mockMvc.perform(post("/staff/tickets/" + ticket1.getId() + "/reassign")
                        .with(user("staff01").roles("STAFF"))
                        .with(csrf())
                        .param("examId", String.valueOf(exam.getId()))
                        .param("newRoomSessionId", String.valueOf(rs2.getId()))
                        .param("reason", "Chuyển sang ca 2 phòng B"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMsg"));

        ExamTicket revokedOld = examTicketRepository.findById(ticket1.getId()).orElseThrow();
        assertThat(revokedOld.getStatus()).isEqualTo(TicketStatus.REVOKED);
        assertThat(ticketService.verifyQrPayload(qrPayload, LocalDateTime.of(2026, 12, 5, 8, 15)).reasonCode())
                .isEqualTo("TICKET_REVOKED");

        // Ảnh PNG của vé đã hủy trả 410 GONE
        mockMvc.perform(get("/student/tickets/" + ticket1.getId() + "/qr.png")
                        .with(user("sv001").roles("STUDENT")))
                .andExpect(status().isGone());

        ExamTicket ticket2 = ticketService.listTicketsForStudent(sv001.getId()).stream()
                .filter(t -> t.getRegistration().getId().equals(reg.getId()) && t.getStatus() == TicketStatus.ISSUED)
                .findFirst()
                .orElseThrow();
        assertThat(ticket2.getId()).isNotEqualTo(ticket1.getId());
        assertThat(ticket2.getRoomSession().getId()).isEqualTo(rs2.getId());
        assertThat(ticketService.verifyQrPayload(ticketService.buildQrPayload(ticket2),
                LocalDateTime.of(2026, 12, 6, 13, 20)).valid()).isTrue();

        // Kiểm tra render giao diện lịch thi sinh viên & quản lý vé cán bộ
        mockMvc.perform(get("/student/schedule").with(user("sv001").roles("STUDENT")))
                .andExpect(status().isOk())
                .andExpect(view().name("student/schedule"));
        mockMvc.perform(get("/staff/tickets").param("examId", String.valueOf(exam.getId()))
                        .with(user("staff01").roles("STAFF")))
                .andExpect(status().isOk())
                .andExpect(view().name("staff/tickets"));

        List<String> actions = auditLogRepository.findAll().stream().map(AuditLog::getAction).toList();
        assertThat(actions).contains("CREATE_ROOM_SESSION", "ISSUE_EXAM_TICKET", "REASSIGN_EXAM_TICKET");
    }
}
