package com.exam.model;

public enum RecheckStatus {
    PENDING("Chờ quét lại"),
    COMPLETED_GREEN("Đạt - Khớp thí sinh"),
    COMPLETED_RED("Cảnh báo - Không khớp"),
    SKIPPED("Bỏ qua");

    private final String displayName;

    RecheckStatus(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
