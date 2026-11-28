package com.exam.model;

public enum Role {
    STAFF("Cán bộ khảo thí"),
    PROCTOR("Giám thị"),
    STUDENT("Sinh viên");

    private final String displayName;

    Role(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
