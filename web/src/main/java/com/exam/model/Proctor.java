package com.exam.model;

import jakarta.persistence.*;

@Entity
@Table(name = "proctors")
public class Proctor {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    @Column(name = "proctor_code", nullable = false, unique = true, length = 32)
    private String proctorCode;

    @Column(length = 120)
    private String department;

    @Column(name = "max_shifts_per_day", nullable = false)
    private int maxShiftsPerDay = 2;

    @Column(nullable = false)
    private boolean active = true;

    public Long getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public void setUser(User user) {
        this.user = user;
    }

    public String getProctorCode() {
        return proctorCode;
    }

    public void setProctorCode(String proctorCode) {
        this.proctorCode = proctorCode;
    }

    public String getDepartment() {
        return department;
    }

    public void setDepartment(String department) {
        this.department = department;
    }

    public int getMaxShiftsPerDay() {
        return maxShiftsPerDay;
    }

    public void setMaxShiftsPerDay(int maxShiftsPerDay) {
        this.maxShiftsPerDay = maxShiftsPerDay;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }
}
