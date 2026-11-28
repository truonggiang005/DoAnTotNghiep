package com.exam.model;

public enum RoomReportStatus {
    DRAFT("Bản nháp"),
    CONFIRMED("Giám thị đã xác nhận"),
    LOCKED("Khảo thí đã chốt");

    private final String displayName;

    RoomReportStatus(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
