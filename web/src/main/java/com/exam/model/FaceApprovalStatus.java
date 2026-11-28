package com.exam.model;

public enum FaceApprovalStatus {
    PENDING("Chờ duyệt"),
    APPROVED("Đã duyệt"),
    REJECTED("Từ chối"),
    EXPIRED("Đã thu hồi / Hết hạn");

    private final String displayName;

    FaceApprovalStatus(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
