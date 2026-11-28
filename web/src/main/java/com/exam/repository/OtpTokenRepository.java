package com.exam.repository;

import com.exam.model.OtpPurpose;
import com.exam.model.OtpToken;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OtpTokenRepository extends JpaRepository<OtpToken, Long> {
    Optional<OtpToken> findTopByUserIdAndPurposeAndUsedAtIsNullOrderByCreatedAtDesc(Long userId, OtpPurpose purpose);
    List<OtpToken> findByUserIdAndPurposeAndUsedAtIsNull(Long userId, OtpPurpose purpose);
}
