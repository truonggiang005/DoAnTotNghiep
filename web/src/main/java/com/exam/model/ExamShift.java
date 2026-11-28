package com.exam.model;

import jakarta.persistence.*;
import java.time.LocalDate;
import java.time.LocalTime;

@Entity
@Table(name = "exam_shifts", uniqueConstraints = {
        @UniqueConstraint(name = "uk_exam_shift_code", columnNames = {"exam_id", "shift_code"})
})
public class ExamShift {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "exam_id", nullable = false)
    private Exam exam;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "subject_id", nullable = false)
    private Subject subject;

    @Column(name = "shift_code", nullable = false, length = 32)
    private String shiftCode;

    @Column(name = "exam_date", nullable = false)
    private LocalDate examDate;

    @Column(name = "start_time", nullable = false)
    private LocalTime startTime;

    @Column(name = "end_time", nullable = false)
    private LocalTime endTime;

    @Column(name = "checkin_open_minutes_before", nullable = false)
    private int checkinOpenMinutesBefore = 30;

    @Column(name = "checkin_close_minutes_after", nullable = false)
    private int checkinCloseMinutesAfter = 15;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ShiftStatus status = ShiftStatus.SCHEDULED;

    public Long getId() {
        return id;
    }

    public Exam getExam() {
        return exam;
    }

    public void setExam(Exam exam) {
        this.exam = exam;
    }

    public Subject getSubject() {
        return subject;
    }

    public void setSubject(Subject subject) {
        this.subject = subject;
    }

    public String getShiftCode() {
        return shiftCode;
    }

    public void setShiftCode(String shiftCode) {
        this.shiftCode = shiftCode;
    }

    public LocalDate getExamDate() {
        return examDate;
    }

    public void setExamDate(LocalDate examDate) {
        this.examDate = examDate;
    }

    public LocalTime getStartTime() {
        return startTime;
    }

    public void setStartTime(LocalTime startTime) {
        this.startTime = startTime;
    }

    public LocalTime getEndTime() {
        return endTime;
    }

    public void setEndTime(LocalTime endTime) {
        this.endTime = endTime;
    }

    public int getCheckinOpenMinutesBefore() {
        return checkinOpenMinutesBefore;
    }

    public void setCheckinOpenMinutesBefore(int checkinOpenMinutesBefore) {
        this.checkinOpenMinutesBefore = checkinOpenMinutesBefore;
    }

    public int getCheckinCloseMinutesAfter() {
        return checkinCloseMinutesAfter;
    }

    public void setCheckinCloseMinutesAfter(int checkinCloseMinutesAfter) {
        this.checkinCloseMinutesAfter = checkinCloseMinutesAfter;
    }

    public ShiftStatus getStatus() {
        return status;
    }

    public void setStatus(ShiftStatus status) {
        this.status = status;
    }
}
