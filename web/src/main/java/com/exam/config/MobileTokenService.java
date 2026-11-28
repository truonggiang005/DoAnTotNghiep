package com.exam.config;

import com.exam.model.Role;
import com.exam.model.User;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class MobileTokenService {

    public enum TokenScope {
        PRE_OTP,
        FULL
    }

    public record MobileSession(
            String token,
            Long userId,
            String username,
            Role role,
            TokenScope scope,
            Instant expiresAt
    ) {
    }

    private static final long PRE_OTP_TTL_SECONDS = 300;
    private static final long ACCESS_TTL_SECONDS = 12 * 3600;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final Map<String, MobileSession> sessions = new ConcurrentHashMap<>();

    public String issuePreOtpToken(User user) {
        return createToken(user, TokenScope.PRE_OTP, PRE_OTP_TTL_SECONDS);
    }

    public String issueAccessToken(User user) {
        return createToken(user, TokenScope.FULL, ACCESS_TTL_SECONDS);
    }

    public Optional<MobileSession> resolve(String token, TokenScope expectedScope) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        MobileSession session = sessions.get(token.trim());
        if (session == null) {
            return Optional.empty();
        }
        if (session.expiresAt().isBefore(Instant.now())) {
            sessions.remove(token.trim());
            return Optional.empty();
        }
        if (session.scope() != expectedScope) {
            return Optional.empty();
        }
        return Optional.of(session);
    }

    public void revoke(String token) {
        if (token != null && !token.isBlank()) {
            sessions.remove(token.trim());
        }
    }

    private String createToken(User user, TokenScope scope, long ttlSeconds) {
        cleanupExpired();
        byte[] raw = new byte[32];
        SECURE_RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        sessions.put(token, new MobileSession(
                token,
                user.getId(),
                user.getUsername(),
                user.getRole(),
                scope,
                Instant.now().plusSeconds(ttlSeconds)
        ));
        return token;
    }

    private void cleanupExpired() {
        if (sessions.size() > 500) {
            Instant now = Instant.now();
            sessions.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now));
        }
    }
}
