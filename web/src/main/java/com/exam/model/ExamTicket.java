package com.exam.model;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "exam_tickets")
public class ExamTicket {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "registration_id", nullable = false)
    private ExamRegistration registration;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "student_id", nullable = false)
    private Student student;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "room_session_id", nullable = false)
    private ExamRoomSession roomSession;

    @Column(name = "seat_number", length = 20)
    private String seatNumber;

    @Column(name = "ticket_uuid", nullable = false, unique = true, length = 36)
    private String ticketUuid;

    @Column(nullable = false, length = 128)
    private String signature;

    @Column(name = "key_version", nullable = false, length = 20)
    private String keyVersion;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 25)
    private TicketStatus status = TicketStatus.ISSUED;

    @Column(name = "retry_count", nullable = false)
    private int retryCount = 0;

    @Column(name = "active_session_token", length = 64)
    private String activeSessionToken;

    @Column(name = "active_device_fingerprint", length = 128)
    private String activeDeviceFingerprint;

    @Column(name = "session_expires_at")
    private Instant sessionExpiresAt;

    @Column(name = "checked_in_at")
    private Instant checkedInAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "verified_method", length = 25)
    private VerifiedMethod verifiedMethod;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "override_by")
    private User overrideBy;

    @Column(name = "override_reason", length = 300)
    private String overrideReason;

    @Column(name = "issued_at", nullable = false, updatable = false)
    private Instant issuedAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revoked_reason", length = 300)
    private String revokedReason;

    public Long getId() {
        return id;
    }

    public ExamRegistration getRegistration() {
        return registration;
    }

    public void setRegistration(ExamRegistration registration) {
        this.registration = registration;
    }

    public Student getStudent() {
        return student;
    }

    public void setStudent(Student student) {
        this.student = student;
    }

    public ExamRoomSession getRoomSession() {
        return roomSession;
    }

    public void setRoomSession(ExamRoomSession roomSession) {
        this.roomSession = roomSession;
    }

    public String getSeatNumber() {
        return seatNumber;
    }

    public void setSeatNumber(String seatNumber) {
        this.seatNumber = seatNumber;
    }

    public String getTicketUuid() {
        return ticketUuid;
    }

    public void setTicketUuid(String ticketUuid) {
        this.ticketUuid = ticketUuid;
    }

    public String getSignature() {
        return signature;
    }

    public void setSignature(String signature) {
        this.signature = signature;
    }

    public String getKeyVersion() {
        return keyVersion;
    }

    public void setKeyVersion(String keyVersion) {
        this.keyVersion = keyVersion;
    }

    public TicketStatus getStatus() {
        return status;
    }

    public void setStatus(TicketStatus status) {
        this.status = status;
    }

    public int getRetryCount() {
        return retryCount;
    }

    public void setRetryCount(int retryCount) {
        this.retryCount = retryCount;
    }

    public String getActiveSessionToken() {
        return activeSessionToken;
    }

    public void setActiveSessionToken(String activeSessionToken) {
        this.activeSessionToken = activeSessionToken;
    }

    public String getActiveDeviceFingerprint() {
        return activeDeviceFingerprint;
    }

    public void setActiveDeviceFingerprint(String activeDeviceFingerprint) {
        this.activeDeviceFingerprint = activeDeviceFingerprint;
    }

    public Instant getSessionExpiresAt() {
        return sessionExpiresAt;
    }

    public void setSessionExpiresAt(Instant sessionExpiresAt) {
        this.sessionExpiresAt = sessionExpiresAt;
    }

    public Instant getCheckedInAt() {
        return checkedInAt;
    }

    public void setCheckedInAt(Instant checkedInAt) {
        this.checkedInAt = checkedInAt;
    }

    public VerifiedMethod getVerifiedMethod() {
        return verifiedMethod;
    }

    public void setVerifiedMethod(VerifiedMethod verifiedMethod) {
        this.verifiedMethod = verifiedMethod;
    }

    public User getOverrideBy() {
        return overrideBy;
    }

    public void setOverrideBy(User overrideBy) {
        this.overrideBy = overrideBy;
    }

    public String getOverrideReason() {
        return overrideReason;
    }

    public void setOverrideReason(String overrideReason) {
        this.overrideReason = overrideReason;
    }

    public Instant getIssuedAt() {
        return issuedAt;
    }

    public void setIssuedAt(Instant issuedAt) {
        this.issuedAt = issuedAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public void setRevokedAt(Instant revokedAt) {
        this.revokedAt = revokedAt;
    }

    public String getRevokedReason() {
        return revokedReason;
    }

    public void setRevokedReason(String revokedReason) {
        this.revokedReason = revokedReason;
    }
}
