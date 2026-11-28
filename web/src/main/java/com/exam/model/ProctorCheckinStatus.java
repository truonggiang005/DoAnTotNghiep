package com.exam.model;

public enum ProctorCheckinStatus {
    ASSIGNED("Chưa check-in"),
    CHECKED_IN("Đã check-in"),
    ABSENT("Vắng mặt"),
    REPLACED("Đã thay thế");

    private final String displayName;

    ProctorCheckinStatus(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
