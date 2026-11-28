package com.exam.model;

public enum ExamStatus {
    DRAFT("Nháp"),
    PUBLISHED("Đã công bố"),
    ONGOING("Đang diễn ra"),
    COMPLETED("Đã kết thúc"),
    ARCHIVED("Lưu trữ");

    private final String displayName;

    ExamStatus(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
