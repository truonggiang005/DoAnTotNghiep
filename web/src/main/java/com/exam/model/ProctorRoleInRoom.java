package com.exam.model;

public enum ProctorRoleInRoom {
    CHIEF("Giám thị 1"),
    ASSISTANT("Giám thị 2"),
    RESERVE("Dự phòng");

    private final String displayName;

    ProctorRoleInRoom(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
