package com.exam.model;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "verification_attempts")
public class VerificationAttempt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "ticket_id", nullable = false)
    private ExamTicket ticket;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "room_session_id", nullable = false)
    private ExamRoomSession roomSession;

    @Enumerated(EnumType.STRING)
    @Column(name = "attempt_type", nullable = false, length = 25)
    private AttemptType attemptType = AttemptType.ENTRY_CHECKIN;

    @Column(name = "session_token", length = 64)
    private String sessionToken;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "station_user_id")
    private User stationUser;

    @Column(name = "similarity_score")
    private Double similarityScore;

    @Column(name = "liveness_score")
    private Double livenessScore;

    @Column(name = "quality_score")
    private Double qualityScore;

    @Column(name = "threshold_match")
    private Double thresholdMatch;

    @Column(name = "threshold_liveness")
    private Double thresholdLiveness;

    @Column(nullable = false, length = 20)
    private String decision;

    @Column(name = "reason_code", length = 60)
    private String reasonCode;

    @Column(name = "latency_ms", nullable = false)
    private int latencyMs = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public ExamTicket getTicket() {
        return ticket;
    }

    public void setTicket(ExamTicket ticket) {
        this.ticket = ticket;
    }

    public ExamRoomSession getRoomSession() {
        return roomSession;
    }

    public void setRoomSession(ExamRoomSession roomSession) {
        this.roomSession = roomSession;
    }

    public AttemptType getAttemptType() {
        return attemptType;
    }

    public void setAttemptType(AttemptType attemptType) {
        this.attemptType = attemptType;
    }

    public String getSessionToken() {
        return sessionToken;
    }

    public void setSessionToken(String sessionToken) {
        this.sessionToken = sessionToken;
    }

    public User getStationUser() {
        return stationUser;
    }

    public void setStationUser(User stationUser) {
        this.stationUser = stationUser;
    }

    public Double getSimilarityScore() {
        return similarityScore;
    }

    public void setSimilarityScore(Double similarityScore) {
        this.similarityScore = similarityScore;
    }

    public Double getLivenessScore() {
        return livenessScore;
    }

    public void setLivenessScore(Double livenessScore) {
        this.livenessScore = livenessScore;
    }

    public Double getQualityScore() {
        return qualityScore;
    }

    public void setQualityScore(Double qualityScore) {
        this.qualityScore = qualityScore;
    }

    public Double getThresholdMatch() {
        return thresholdMatch;
    }

    public void setThresholdMatch(Double thresholdMatch) {
        this.thresholdMatch = thresholdMatch;
    }

    public Double getThresholdLiveness() {
        return thresholdLiveness;
    }

    public void setThresholdLiveness(Double thresholdLiveness) {
        this.thresholdLiveness = thresholdLiveness;
    }

    public String getDecision() {
        return decision;
    }

    public void setDecision(String decision) {
        this.decision = decision;
    }

    public String getReasonCode() {
        return reasonCode;
    }

    public void setReasonCode(String reasonCode) {
        this.reasonCode = reasonCode;
    }

    public int getLatencyMs() {
        return latencyMs;
    }

    public void setLatencyMs(int latencyMs) {
        this.latencyMs = latencyMs;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
