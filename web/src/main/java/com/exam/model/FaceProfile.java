package com.exam.model;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "face_profiles")
public class FaceProfile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "student_id", nullable = false)
    private Student student;

    @Column(name = "photo_encrypted_path", length = 260)
    private String photoEncryptedPath;

    @Column(name = "photo_content_type", length = 50)
    private String photoContentType;

    @Column(name = "embedding_encrypted", length = 16384)
    private byte[] embeddingEncrypted;

    @Column(name = "embedding_iv", length = 32)
    private byte[] embeddingIv;

    @Column(name = "key_version", length = 20)
    private String keyVersion;

    @Column(name = "model_version", length = 80)
    private String modelVersion;

    @Column(name = "quality_score")
    private Double qualityScore;

    @Column(name = "quality_metrics_json", columnDefinition = "TEXT")
    private String qualityMetricsJson;

    @Enumerated(EnumType.STRING)
    @Column(name = "approval_status", nullable = false, length = 20)
    private FaceApprovalStatus approvalStatus = FaceApprovalStatus.PENDING;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reviewed_by")
    private User reviewedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "reject_reason", length = 300)
    private String rejectReason;

    @Column(name = "is_active", nullable = false)
    private boolean isActive = false;

    @Column(name = "purge_after", nullable = false)
    private Instant purgeAfter;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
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

    public String getPhotoEncryptedPath() {
        return photoEncryptedPath;
    }

    public void setPhotoEncryptedPath(String photoEncryptedPath) {
        this.photoEncryptedPath = photoEncryptedPath;
    }

    public String getPhotoContentType() {
        return photoContentType;
    }

    public void setPhotoContentType(String photoContentType) {
        this.photoContentType = photoContentType;
    }

    public byte[] getEmbeddingEncrypted() {
        return embeddingEncrypted;
    }

    public void setEmbeddingEncrypted(byte[] embeddingEncrypted) {
        this.embeddingEncrypted = embeddingEncrypted;
    }

    public byte[] getEmbeddingIv() {
        return embeddingIv;
    }

    public void setEmbeddingIv(byte[] embeddingIv) {
        this.embeddingIv = embeddingIv;
    }

    public String getKeyVersion() {
        return keyVersion;
    }

    public void setKeyVersion(String keyVersion) {
        this.keyVersion = keyVersion;
    }

    public String getModelVersion() {
        return modelVersion;
    }

    public void setModelVersion(String modelVersion) {
        this.modelVersion = modelVersion;
    }

    public Double getQualityScore() {
        return qualityScore;
    }

    public void setQualityScore(Double qualityScore) {
        this.qualityScore = qualityScore;
    }

    public String getQualityMetricsJson() {
        return qualityMetricsJson;
    }

    public void setQualityMetricsJson(String qualityMetricsJson) {
        this.qualityMetricsJson = qualityMetricsJson;
    }

    public FaceApprovalStatus getApprovalStatus() {
        return approvalStatus;
    }

    public void setApprovalStatus(FaceApprovalStatus approvalStatus) {
        this.approvalStatus = approvalStatus;
    }

    public User getReviewedBy() {
        return reviewedBy;
    }

    public void setReviewedBy(User reviewedBy) {
        this.reviewedBy = reviewedBy;
    }

    public Instant getReviewedAt() {
        return reviewedAt;
    }

    public void setReviewedAt(Instant reviewedAt) {
        this.reviewedAt = reviewedAt;
    }

    public String getRejectReason() {
        return rejectReason;
    }

    public void setRejectReason(String rejectReason) {
        this.rejectReason = rejectReason;
    }

    public boolean isActive() {
        return isActive;
    }

    public void setActive(boolean active) {
        isActive = active;
    }

    public Instant getPurgeAfter() {
        return purgeAfter;
    }

    public void setPurgeAfter(Instant purgeAfter) {
        this.purgeAfter = purgeAfter;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
