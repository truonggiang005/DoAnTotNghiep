package com.exam.model;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "room_reports")
public class RoomReport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "room_session_id", nullable = false, unique = true)
    private ExamRoomSession roomSession;

    @Column(name = "total_assigned", nullable = false)
    private int totalAssigned;

    @Column(name = "total_checked_in_green", nullable = false)
    private int totalCheckedInGreen;

    @Column(name = "total_manual_approved", nullable = false)
    private int totalManualApproved;

    @Column(name = "total_rejected_or_absent", nullable = false)
    private int totalRejectedOrAbsent;

    @Column(name = "total_incidents", nullable = false)
    private int totalIncidents;

    @Column(name = "total_rechecks", nullable = false)
    private int totalRechecks;

    @Column(name = "summary_note", columnDefinition = "TEXT")
    private String summaryNote;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "confirmed_by_proctor_id")
    private User confirmedByProctor;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RoomReportStatus status = RoomReportStatus.DRAFT;

    public Long getId() {
        return id;
    }

    public ExamRoomSession getRoomSession() {
        return roomSession;
    }

    public void setRoomSession(ExamRoomSession roomSession) {
        this.roomSession = roomSession;
    }

    public int getTotalAssigned() {
        return totalAssigned;
    }

    public void setTotalAssigned(int totalAssigned) {
        this.totalAssigned = totalAssigned;
    }

    public int getTotalCheckedInGreen() {
        return totalCheckedInGreen;
    }

    public void setTotalCheckedInGreen(int totalCheckedInGreen) {
        this.totalCheckedInGreen = totalCheckedInGreen;
    }

    public int getTotalManualApproved() {
        return totalManualApproved;
    }

    public void setTotalManualApproved(int totalManualApproved) {
        this.totalManualApproved = totalManualApproved;
    }

    public int getTotalRejectedOrAbsent() {
        return totalRejectedOrAbsent;
    }

    public void setTotalRejectedOrAbsent(int totalRejectedOrAbsent) {
        this.totalRejectedOrAbsent = totalRejectedOrAbsent;
    }

    public int getTotalIncidents() {
        return totalIncidents;
    }

    public void setTotalIncidents(int totalIncidents) {
        this.totalIncidents = totalIncidents;
    }

    public int getTotalRechecks() {
        return totalRechecks;
    }

    public void setTotalRechecks(int totalRechecks) {
        this.totalRechecks = totalRechecks;
    }

    public String getSummaryNote() {
        return summaryNote;
    }

    public void setSummaryNote(String summaryNote) {
        this.summaryNote = summaryNote;
    }

    public User getConfirmedByProctor() {
        return confirmedByProctor;
    }

    public void setConfirmedByProctor(User confirmedByProctor) {
        this.confirmedByProctor = confirmedByProctor;
    }

    public Instant getConfirmedAt() {
        return confirmedAt;
    }

    public void setConfirmedAt(Instant confirmedAt) {
        this.confirmedAt = confirmedAt;
    }

    public RoomReportStatus getStatus() {
        return status;
    }

    public void setStatus(RoomReportStatus status) {
        this.status = status;
    }
}
