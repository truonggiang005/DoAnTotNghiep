package com.exam.service;

import com.exam.config.AppProperties;
import com.exam.model.OtpPurpose;
import com.exam.model.OtpToken;
import com.exam.model.User;
import com.exam.repository.OtpTokenRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Service
public class OtpService {

    private static final Logger log = LoggerFactory.getLogger(OtpService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    public enum VerifyStatus {
        VALID,
        EXPIRED,
        TOO_MANY_ATTEMPTS,
        INVALID_CODE,
        NOT_FOUND
    }

    public record VerifyResult(VerifyStatus status, int remainingAttempts) {
    }

    private final OtpTokenRepository otpTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final AppProperties appProperties;

    public OtpService(OtpTokenRepository otpTokenRepository,
                      PasswordEncoder passwordEncoder,
                      AppProperties appProperties) {
        this.otpTokenRepository = otpTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.appProperties = appProperties;
    }

    @Transactional
    public String issueOtp(User user, OtpPurpose purpose) {
        Instant now = Instant.now();
        List<OtpToken> activeTokens = otpTokenRepository.findByUserIdAndPurposeAndUsedAtIsNull(user.getId(), purpose);
        for (OtpToken old : activeTokens) {
            old.setUsedAt(now);
        }
        if (!activeTokens.isEmpty()) {
            otpTokenRepository.saveAll(activeTokens);
        }

        String rawCode = String.format("%06d", RANDOM.nextInt(1_000_000));
        OtpToken token = new OtpToken();
        token.setUser(user);
        token.setPurpose(purpose);
        token.setCodeHash(passwordEncoder.encode(rawCode));
        token.setExpiresAt(now.plusSeconds(appProperties.getOtp().getTtlSeconds()));
        token.setAttemptCount(0);
        otpTokenRepository.save(token);

        if (appProperties.getOtp().isDevDisplay()) {
            log.info("[OTP-DEV] Phat hanh OTP cho user='{}', purpose={}, code='{}', het han sau {}s",
                    user.getUsername(), purpose, rawCode, appProperties.getOtp().getTtlSeconds());
        } else {
            log.info("[OTP] Da phat hanh OTP cho user='{}', purpose={}, het han sau {}s",
                    user.getUsername(), purpose, appProperties.getOtp().getTtlSeconds());
        }
        return rawCode;
    }

    @Transactional
    public VerifyResult verifyOtp(User user, String rawCode, OtpPurpose purpose) {
        Optional<OtpToken> latestOpt = otpTokenRepository
                .findTopByUserIdAndPurposeAndUsedAtIsNullOrderByCreatedAtDesc(user.getId(), purpose);
        if (latestOpt.isEmpty()) {
            return new VerifyResult(VerifyStatus.NOT_FOUND, 0);
        }

        OtpToken token = latestOpt.get();
        Instant now = Instant.now();
        int maxAttempts = appProperties.getOtp().getMaxAttempts();

        if (!token.getExpiresAt().isAfter(now)) {
            token.setUsedAt(now);
            otpTokenRepository.save(token);
            return new VerifyResult(VerifyStatus.EXPIRED, 0);
        }

        if (token.getAttemptCount() >= maxAttempts) {
            token.setUsedAt(now);
            otpTokenRepository.save(token);
            return new VerifyResult(VerifyStatus.TOO_MANY_ATTEMPTS, 0);
        }

        String normalized = rawCode == null ? "" : rawCode.trim();
        if (!normalized.isEmpty() && passwordEncoder.matches(normalized, token.getCodeHash())) {
            token.setUsedAt(now);
            otpTokenRepository.save(token);
            return new VerifyResult(VerifyStatus.VALID, maxAttempts - token.getAttemptCount());
        }

        int newAttempts = token.getAttemptCount() + 1;
        token.setAttemptCount(newAttempts);
        if (newAttempts >= maxAttempts) {
            token.setUsedAt(now);
            otpTokenRepository.save(token);
            return new VerifyResult(VerifyStatus.TOO_MANY_ATTEMPTS, 0);
        }
        otpTokenRepository.save(token);
        return new VerifyResult(VerifyStatus.INVALID_CODE, maxAttempts - newAttempts);
    }
}
