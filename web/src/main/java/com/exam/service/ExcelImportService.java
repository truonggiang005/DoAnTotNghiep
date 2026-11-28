package com.exam.service;

import com.exam.model.User;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

@Service
public class ExcelImportService {

    public enum ImportType {
        STUDENTS("Sinh viên",
                new String[]{"student_code", "full_name", "email", "phone", "class_name", "faculty", "dob", "id_card_number"},
                new String[]{"SV202601", "Nguyễn Hoàng Nam", "sv202601@exam.local", "0902000001", "D22CNTT01", "Công nghệ thông tin", "2004-08-20", "001204000111"}),
        PROCTORS("Giám thị",
                new String[]{"proctor_code", "full_name", "email", "phone", "department", "max_shifts_per_day"},
                new String[]{"GV202601", "Phạm Minh Tuấn", "gv202601@exam.local", "0903000001", "Bộ môn Mạng & An toàn", "2"}),
        ROOMS("Phòng thi",
                new String[]{"room_code", "building", "capacity", "required_proctors"},
                new String[]{"A101", "Nhà A1", "40", "2"}),
        REGISTRATIONS("Đăng ký thi",
                new String[]{"exam_code", "subject_code", "student_code"},
                new String[]{"HK1-2026", "INT1301", "SV202601"});

        private final String displayName;
        private final String[] headers;
        private final String[] sampleRow;

        ImportType(String displayName, String[] headers, String[] sampleRow) {
            this.displayName = displayName;
            this.headers = headers;
            this.sampleRow = sampleRow;
        }

        public String getDisplayName() {
            return displayName;
        }

        public String[] getHeaders() {
            return headers;
        }
    }

    public record ImportReport(ImportType type, int totalRows, int successCount, List<String> errors) {
    }

    private static final DateTimeFormatter DMY_FORMAT = DateTimeFormatter.ofPattern("d/M/yyyy");

    private final ExamDataService examDataService;
    private final AuditLogService auditLogService;

    public ExcelImportService(ExamDataService examDataService, AuditLogService auditLogService) {
        this.examDataService = examDataService;
        this.auditLogService = auditLogService;
    }

    public byte[] generateTemplate(ImportType type) {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet(type.name());
            Font boldFont = workbook.createFont();
            boldFont.setBold(true);
            CellStyle headerStyle = workbook.createCellStyle();
            headerStyle.setFont(boldFont);

            Row headerRow = sheet.createRow(0);
            for (int i = 0; i < type.headers.length; i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(type.headers[i]);
                cell.setCellStyle(headerStyle);
                sheet.autoSizeColumn(i);
                sheet.setColumnWidth(i, Math.max(sheet.getColumnWidth(i), 4500));
            }

            Row sample = sheet.createRow(1);
            for (int i = 0; i < type.sampleRow.length; i++) {
                sample.createCell(i).setCellValue(type.sampleRow[i]);
            }

            workbook.write(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Không tạo được file Excel mẫu", ex);
        }
    }

    public ImportReport importExcel(ImportType type, MultipartFile file, User actor, HttpServletRequest request) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Vui lòng chọn file Excel (.xlsx) để nhập.");
        }
        String filename = file.getOriginalFilename();
        if (filename != null && !filename.toLowerCase().endsWith(".xlsx")) {
            throw new IllegalArgumentException("Hệ thống chỉ hỗ trợ định dạng .xlsx.");
        }

        int totalRows = 0;
        int successCount = 0;
        List<String> errors = new ArrayList<>();
        DataFormatter formatter = new DataFormatter();

        try (InputStream in = file.getInputStream(); Workbook workbook = WorkbookFactory.create(in)) {
            if (workbook.getNumberOfSheets() == 0) {
                throw new IllegalArgumentException("File Excel không có sheet nào.");
            }
            Sheet sheet = workbook.getSheetAt(0);
            validateHeaderRow(sheet.getRow(0), type, formatter);

            for (int rowIdx = 1; rowIdx <= sheet.getLastRowNum(); rowIdx++) {
                Row row = sheet.getRow(rowIdx);
                if (isRowBlank(row, type.headers.length, formatter)) {
                    continue;
                }
                totalRows++;
                int excelLine = rowIdx + 1;
                try {
                    processRow(type, row, formatter, actor, request);
                    successCount++;
                } catch (Exception ex) {
                    errors.add("Dòng " + excelLine + ": " + ex.getMessage());
                }
            }
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Không đọc được file Excel hợp lệ: " + ex.getMessage(), ex);
        }

        auditLogService.record(actor, actor.getUsername(), "IMPORT_EXCEL", type.name(), null,
                "Nhập " + type.displayName + ": thành công " + successCount + "/" + totalRows
                        + (errors.isEmpty() ? "" : ", lỗi " + errors.size()),
                request);

        return new ImportReport(type, totalRows, successCount, errors);
    }

    private void validateHeaderRow(Row header, ImportType type, DataFormatter formatter) {
        if (header == null) {
            throw new IllegalArgumentException("Thiếu dòng tiêu đề (dòng 1) trong file Excel.");
        }
        for (int i = 0; i < type.headers.length; i++) {
            String expected = type.headers[i];
            String actual = cellText(header, i, formatter);
            if (!expected.equalsIgnoreCase(actual)) {
                throw new IllegalArgumentException("Sai cột tiêu đề tại cột " + (i + 1)
                        + ": mong đợi '" + expected + "', nhận được '" + actual + "'. Hãy tải file mẫu chuẩn.");
            }
        }
    }

    private void processRow(ImportType type, Row row, DataFormatter formatter,
                            User actor, HttpServletRequest request) {
        switch (type) {
            case STUDENTS -> examDataService.createStudent(
                    cellText(row, 0, formatter),
                    cellText(row, 1, formatter),
                    cellText(row, 2, formatter),
                    cellText(row, 3, formatter),
                    cellText(row, 4, formatter),
                    cellText(row, 5, formatter),
                    parseOptionalDate(cellText(row, 6, formatter), "Ngày sinh"),
                    cellText(row, 7, formatter),
                    actor, request
            );
            case PROCTORS -> examDataService.createProctor(
                    cellText(row, 0, formatter),
                    cellText(row, 1, formatter),
                    cellText(row, 2, formatter),
                    cellText(row, 3, formatter),
                    cellText(row, 4, formatter),
                    parsePositiveInt(cellText(row, 5, formatter), "Số ca tối đa/ngày", 2),
                    actor, request
            );
            case ROOMS -> examDataService.createRoom(
                    cellText(row, 0, formatter),
                    cellText(row, 1, formatter),
                    parsePositiveInt(cellText(row, 2, formatter), "Sức chứa", -1),
                    parsePositiveInt(cellText(row, 3, formatter), "Số giám thị tối thiểu", 2),
                    actor, request
            );
            case REGISTRATIONS -> examDataService.registerStudentByCodes(
                    cellText(row, 0, formatter),
                    cellText(row, 1, formatter),
                    cellText(row, 2, formatter),
                    actor, request
            );
        }
    }

    private boolean isRowBlank(Row row, int colCount, DataFormatter formatter) {
        if (row == null) {
            return true;
        }
        for (int i = 0; i < colCount; i++) {
            if (!cellText(row, i, formatter).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private String cellText(Row row, int colIndex, DataFormatter formatter) {
        Cell cell = row.getCell(colIndex);
        if (cell == null) {
            return "";
        }
        return formatter.formatCellValue(cell).trim();
    }

    private int parsePositiveInt(String raw, String label, int defaultIfBlank) {
        if (raw == null || raw.isBlank()) {
            if (defaultIfBlank > 0) {
                return defaultIfBlank;
            }
            throw new IllegalArgumentException(label + " không được để trống.");
        }
        try {
            int val = Integer.parseInt(raw.trim());
            if (val <= 0) {
                throw new IllegalArgumentException(label + " phải là số nguyên dương.");
            }
            return val;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + " không phải số nguyên hợp lệ: '" + raw + "'.");
        }
    }

    private LocalDate parseOptionalDate(String raw, String label) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException ignored) {
            try {
                return LocalDate.parse(raw.trim(), DMY_FORMAT);
            } catch (DateTimeParseException ex) {
                throw new IllegalArgumentException(label + " sai định dạng (dùng yyyy-MM-dd hoặc dd/MM/yyyy): '" + raw + "'.");
            }
        }
    }
}
