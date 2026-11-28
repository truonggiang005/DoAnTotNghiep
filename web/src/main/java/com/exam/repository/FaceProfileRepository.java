package com.exam.repository;

import com.exam.model.FaceApprovalStatus;
import com.exam.model.FaceProfile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface FaceProfileRepository extends JpaRepository<FaceProfile, Long> {
    List<FaceProfile> findByStudentIdOrderByCreatedAtDesc(Long studentId);
    Optional<FaceProfile> findFirstByStudentIdAndIsActiveTrueAndApprovalStatus(Long studentId, FaceApprovalStatus status);
    List<FaceProfile> findByApprovalStatusOrderByCreatedAtDesc(FaceApprovalStatus status);
    List<FaceProfile> findAllByOrderByCreatedAtDesc();
    List<FaceProfile> findByApprovalStatusNotAndPurgeAfterBefore(FaceApprovalStatus status, Instant cutoff);
    long countByApprovalStatus(FaceApprovalStatus status);
}
