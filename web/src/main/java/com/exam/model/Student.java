package com.exam.model;

import jakarta.persistence.*;
import java.time.LocalDate;

@Entity
@Table(name = "students")
public class Student {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    @Column(name = "student_code", nullable = false, unique = true, length = 32)
    private String studentCode;

    @Column(name = "class_name", length = 64)
    private String className;

    @Column(length = 100)
    private String faculty;

    private LocalDate dob;

    @Column(name = "id_card_number", length = 32)
    private String idCardNumber;

    @Column(name = "no_face_bypass_allowed", nullable = false)
    private boolean noFaceBypassAllowed = false;

    public Long getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public void setUser(User user) {
        this.user = user;
    }

    public String getStudentCode() {
        return studentCode;
    }

    public void setStudentCode(String studentCode) {
        this.studentCode = studentCode;
    }

    public String getClassName() {
        return className;
    }

    public void setClassName(String className) {
        this.className = className;
    }

    public String getFaculty() {
        return faculty;
    }

    public void setFaculty(String faculty) {
        this.faculty = faculty;
    }

    public LocalDate getDob() {
        return dob;
    }

    public void setDob(LocalDate dob) {
        this.dob = dob;
    }

    public String getIdCardNumber() {
        return idCardNumber;
    }

    public void setIdCardNumber(String idCardNumber) {
        this.idCardNumber = idCardNumber;
    }

    public boolean isNoFaceBypassAllowed() {
        return noFaceBypassAllowed;
    }

    public void setNoFaceBypassAllowed(boolean noFaceBypassAllowed) {
        this.noFaceBypassAllowed = noFaceBypassAllowed;
    }
}
