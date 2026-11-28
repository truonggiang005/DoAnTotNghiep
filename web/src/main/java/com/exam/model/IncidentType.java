package com.exam.model;

public enum IncidentType {
    IMPERSONATION_SUSPECTED("Nghi ngờ thi hộ"),
    SPOOF_ATTEMPT("Nghi ngờ giả mạo (ảnh/video)"),
    ID_MISMATCH("Xác nhận giấy tờ ca Đỏ"),
    TECHNICAL_ERROR("Sự cố kỹ thuật"),
    NO_FACE_BYPASS_USED("Dùng lối không dùng mặt"),
    OTHER("Sự cố khác");

    private final String displayName;

    IncidentType(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
