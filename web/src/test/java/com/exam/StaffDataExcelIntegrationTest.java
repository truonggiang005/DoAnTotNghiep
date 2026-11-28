package com.exam;

import com.exam.model.AuditLog;
import com.exam.model.Exam;
import com.exam.model.Subject;
import com.exam.repository.*;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class StaffDataExcelIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ExamRepository examRepository;

    @Autowired
    private SubjectRepository subjectRepository;

    @Autowired
    private ExamShiftRepository examShiftRepository;

    @Autowired
    private RoomRepository roomRepository;

    @Autowired
    private StudentRepository studentRepository;

    @Autowired
    private ProctorRepository proctorRepository;

    @Autowired
    private ExamRegistrationRepository examRegistrationRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Test
    @WithMockUser(username = "staff01", roles = "STAFF")
    void staffCanManageExamSubjectShiftRoomAndImportExcel() throws Exception {
        // 1. Tạo kỳ thi và môn thi
        mockMvc.perform(post("/staff/exams/create")
                        .with(csrf())
                        .param("examCode", "HK1-2026")
                        .param("name", "Kỳ thi cuối kỳ HK1")
                        .param("semester", "2026-1")
                        .param("startDate", "2026-12-01")
                        .param("endDate", "2026-12-15"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/staff/exams"));

        mockMvc.perform(post("/staff/subjects/create")
                        .with(csrf())
                        .param("subjectCode", "INT1301")
                        .param("name", "An toàn thông tin")
                        .param("durationMinutes", "90"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/staff/exams"));

        Exam exam = examRepository.findByExamCodeIgnoreCase("HK1-2026").orElseThrow();
        Subject subject = subjectRepository.findBySubjectCodeIgnoreCase("INT1301").orElseThrow();

        // 2. Tạo ca thi hợp lệ và kiểm tra chặn ca ngoài khoảng ngày thi
        mockMvc.perform(post("/staff/exams/" + exam.getId() + "/shifts/create")
                        .with(csrf())
                        .param("subjectId", String.valueOf(subject.getId()))
                        .param("shiftCode", "CA01")
                        .param("examDate", "2026-12-05")
                        .param("startTime", "08:00")
                        .param("endTime", "09:30"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMsg"));

        mockMvc.perform(post("/staff/exams/" + exam.getId() + "/shifts/create")
                        .with(csrf())
                        .param("subjectId", String.valueOf(subject.getId()))
                        .param("shiftCode", "CA_BAD")
                        .param("examDate", "2026-12-20")
                        .param("startTime", "08:00")
                        .param("endTime", "09:30"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("errorMsg"));

        assertThat(examShiftRepository.countByExamId(exam.getId())).isEqualTo(1);

        // 3. Tải file Excel mẫu Sinh viên & xác nhận cấu trúc hợp lệ
        MvcResult tplResult = mockMvc.perform(get("/staff/import/template").param("type", "STUDENTS"))
                .andExpect(status().isOk())
                .andReturn();
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(tplResult.getResponse().getContentAsByteArray()))) {
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).isEqualTo("student_code");
        }

        // 4. Upload Excel Sinh viên (1 dòng đúng + 1 dòng sai email trống -> báo lỗi đúng dòng 3)
        byte[] studentXlsx = buildWorkbook(
                new String[]{"student_code", "full_name", "email", "phone", "class_name", "faculty", "dob", "id_card_number"},
                new String[]{"SV202610", "Phạm Thu Hà", "sv202610@exam.local", "0905000010", "D22CNTT02", "CNTT", "2004-03-10", "001204000999"},
                new String[]{"SV202611", "Lỗi Thiếu Email", "", "0905000011", "D22CNTT02", "CNTT", "2004-03-11", "001204000888"}
        );
        mockMvc.perform(multipart("/staff/import/upload")
                        .file(new MockMultipartFile("file", "students.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", studentXlsx))
                        .param("type", "STUDENTS")
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("report"));

        assertThat(studentRepository.existsByStudentCodeIgnoreCase("SV202610")).isTrue();
        assertThat(studentRepository.existsByStudentCodeIgnoreCase("SV202611")).isFalse();

        // 5. Upload Excel Phòng thi, Giám thị, và Đăng ký thi
        byte[] roomXlsx = buildWorkbook(
                new String[]{"room_code", "building", "capacity", "required_proctors"},
                new String[]{"B202", "Nhà B2", "35", "2"}
        );
        mockMvc.perform(multipart("/staff/import/upload")
                        .file(new MockMultipartFile("file", "rooms.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", roomXlsx))
                        .param("type", "ROOMS")
                        .with(csrf()))
                .andExpect(status().isOk());
        assertThat(roomRepository.existsByRoomCodeIgnoreCase("B202")).isTrue();

        byte[] proctorXlsx = buildWorkbook(
                new String[]{"proctor_code", "full_name", "email", "phone", "department", "max_shifts_per_day"},
                new String[]{"GV202610", "Hoàng Quốc Việt", "gv202610@exam.local", "0906000010", "Khoa CNTT", "3"}
        );
        mockMvc.perform(multipart("/staff/import/upload")
                        .file(new MockMultipartFile("file", "proctors.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", proctorXlsx))
                        .param("type", "PROCTORS")
                        .with(csrf()))
                .andExpect(status().isOk());
        assertThat(proctorRepository.existsByProctorCodeIgnoreCase("GV202610")).isTrue();

        byte[] regXlsx = buildWorkbook(
                new String[]{"exam_code", "subject_code", "student_code"},
                new String[]{"HK1-2026", "INT1301", "SV202610"}
        );
        mockMvc.perform(multipart("/staff/import/upload")
                        .file(new MockMultipartFile("file", "registrations.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", regXlsx))
                        .param("type", "REGISTRATIONS")
                        .with(csrf()))
                .andExpect(status().isOk());
        assertThat(examRegistrationRepository.countByExamId(exam.getId())).isEqualTo(1);

        List<String> actions = auditLogRepository.findAll().stream().map(AuditLog::getAction).toList();
        assertThat(actions).contains("CREATE_EXAM", "CREATE_SUBJECT", "CREATE_SHIFT", "IMPORT_EXCEL");
    }

    @Test
    @WithMockUser(username = "sv001", roles = "STUDENT")
    void studentCannotAccessStaffDataOrExcelEndpoints() throws Exception {
        mockMvc.perform(get("/staff/exams"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/staff/import"))
                .andExpect(status().isForbidden());
    }

    private byte[] buildWorkbook(String[] header, String[]... rows) throws Exception {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Data");
            Row h = sheet.createRow(0);
            for (int i = 0; i < header.length; i++) {
                h.createCell(i).setCellValue(header[i]);
            }
            for (int r = 0; r < rows.length; r++) {
                Row row = sheet.createRow(r + 1);
                for (int c = 0; c < rows[r].length; c++) {
                    row.createCell(c).setCellValue(rows[r][c]);
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }
}
