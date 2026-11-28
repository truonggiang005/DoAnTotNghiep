package com.exam.model;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "face_consents")
public class FaceConsent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "student_id", nullable = false)
    private Student student;

    @Column(name = "consent_version", nullable = false, length = 30)
    private String consentVersion;

    @Column(nullable = false)
    private boolean agreed = true;

    @Column(name = "agreed_at", nullable = false)
    private Instant agreedAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "retention_expires_at", nullable = false)
    private Instant retentionExpiresAt;

    @Column(name = "ip_address", length = 64)
    private String ipAddress;

    public boolean isCurrentlyActive() {
        return agreed && revokedAt == null && retentionExpiresAt != null && retentionExpiresAt.isAfter(Instant.now());
    }

    public Long getId() {
        return id;
    }

    public Student getStudent() {
        return student;
    }

    public void setStudent(Student student) {
        this.student = student;
    }

    public String getConsentVersion() {
        return consentVersion;
    }

    public void setConsentVersion(String consentVersion) {
        this.consentVersion = consentVersion;
    }

    public boolean isAgreed() {
        return agreed;
    }

    public void setAgreed(boolean agreed) {
        this.agreed = agreed;
    }

    public Instant getAgreedAt() {
        return agreedAt;
    }

    public void setAgreedAt(Instant agreedAt) {
        this.agreedAt = agreedAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public void setRevokedAt(Instant revokedAt) {
        this.revokedAt = revokedAt;
    }

    public Instant getRetentionExpiresAt() {
        return retentionExpiresAt;
    }

    public void setRetentionExpiresAt(Instant retentionExpiresAt) {
        this.retentionExpiresAt = retentionExpiresAt;
    }

    public String getIpAddress() {
        return ipAddress;
    }

    public void setIpAddress(String ipAddress) {
        this.ipAddress = ipAddress;
    }
}
