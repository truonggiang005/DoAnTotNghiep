package com.exam.model;

public enum RecheckTriggerType {
    RANDOM("Chọn ngẫu nhiên"),
    SUSPICIOUS_MANUAL("Giám thị đánh dấu nghi ngờ"),
    SUSPICIOUS_AUTO("Hệ thống gắn cờ nghi ngờ");

    private final String displayName;

    RecheckTriggerType(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
