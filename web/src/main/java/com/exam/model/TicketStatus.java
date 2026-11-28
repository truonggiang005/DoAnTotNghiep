package com.exam.model;

public enum TicketStatus {
    ISSUED("Đã cấp - Sẵn sàng"),
    IN_VERIFICATION("Đang xác thực khuôn mặt"),
    VERIFIED_GREEN("Xanh - Đã điểm danh"),
    RETRY_YELLOW("Vàng - Chờ thử lại 1 lần"),
    FLAGGED_RED("Đỏ - Chờ giám thị đối chiếu"),
    MANUAL_APPROVED("Giám thị duyệt thủ công"),
    MANUAL_REJECTED("Giám thị từ chối"),
    REVOKED("Đã hủy (đổi phòng/ca)"),
    EXPIRED("Hết hạn");

    private final String displayName;

    TicketStatus(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public boolean isTerminalLocked() {
        return this == VERIFIED_GREEN
                || this == MANUAL_APPROVED
                || this == MANUAL_REJECTED
                || this == REVOKED
                || this == EXPIRED;
    }

    public boolean isCheckedIn() {
        return this == VERIFIED_GREEN || this == MANUAL_APPROVED;
    }
}
