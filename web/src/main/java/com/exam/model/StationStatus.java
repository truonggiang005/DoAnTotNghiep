package com.exam.model;

public enum StationStatus {
    NOT_STARTED("Chưa mở trạm"),
    OPEN("Đang mở quét"),
    PAUSED("Tạm dừng"),
    CLOSED("Đã đóng");

    private final String displayName;

    StationStatus(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
