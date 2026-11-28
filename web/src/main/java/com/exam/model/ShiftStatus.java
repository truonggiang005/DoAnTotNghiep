package com.exam.model;

public enum ShiftStatus {
    SCHEDULED("Đã lên lịch"),
    OPEN("Đang mở check-in"),
    IN_PROGRESS("Đang thi"),
    CLOSED("Đã đóng");

    private final String displayName;

    ShiftStatus(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
