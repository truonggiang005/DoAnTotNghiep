package com.exam.model;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "recheck_tasks")
public class RecheckTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "room_session_id", nullable = false)
    private ExamRoomSession roomSession;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "ticket_id", nullable = false)
    private ExamTicket ticket;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, length = 30)
    private RecheckTriggerType triggerType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 25)
    private RecheckStatus status = RecheckStatus.PENDING;

    @Column(length = 300)
    private String note;

    @Column(name = "selected_at", nullable = false, updatable = false)
    private Instant selectedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "proctor_user_id")
    private User proctorUser;

    @PrePersist
    void onCreate() {
        this.selectedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public ExamRoomSession getRoomSession() {
        return roomSession;
    }

    public void setRoomSession(ExamRoomSession roomSession) {
        this.roomSession = roomSession;
    }

    public ExamTicket getTicket() {
        return ticket;
    }

    public void setTicket(ExamTicket ticket) {
        this.ticket = ticket;
    }

    public RecheckTriggerType getTriggerType() {
        return triggerType;
    }

    public void setTriggerType(RecheckTriggerType triggerType) {
        this.triggerType = triggerType;
    }

    public RecheckStatus getStatus() {
        return status;
    }

    public void setStatus(RecheckStatus status) {
        this.status = status;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public Instant getSelectedAt() {
        return selectedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Instant completedAt) {
        this.completedAt = completedAt;
    }

    public User getProctorUser() {
        return proctorUser;
    }

    public void setProctorUser(User proctorUser) {
        this.proctorUser = proctorUser;
    }
}
