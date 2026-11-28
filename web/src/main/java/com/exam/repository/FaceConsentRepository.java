package com.exam.repository;

import com.exam.model.FaceConsent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FaceConsentRepository extends JpaRepository<FaceConsent, Long> {
    Optional<FaceConsent> findTopByStudentIdOrderByAgreedAtDesc(Long studentId);
    List<FaceConsent> findByStudentIdAndAgreedTrueAndRevokedAtIsNull(Long studentId);
}
