package com.exam.service;

import com.exam.config.AppProperties;
import com.exam.model.User;
import com.exam.model.UserStatus;
import com.exam.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Service
public class AuthService implements UserDetailsService {

    private final UserRepository userRepository;
    private final AuditLogService auditLogService;
    private final AppProperties appProperties;

    public AuthService(UserRepository userRepository,
                       AuditLogService auditLogService,
                       AppProperties appProperties) {
        this.userRepository = userRepository;
        this.auditLogService = auditLogService;
        this.appProperties = appProperties;
    }

    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        String normalized = username == null ? "" : username.trim();
        User user = userRepository.findByUsernameIgnoreCase(normalized)
                .orElseThrow(() -> new UsernameNotFoundException("Không tìm thấy tài khoản: " + normalized));

        boolean accountNonLocked = isEffectivelyUnlocked(user);
        boolean enabled = user.getStatus() != UserStatus.INACTIVE;

        return org.springframework.security.core.userdetails.User.withUsername(user.getUsername())
                .password(user.getPasswordHash())
                .authorities(List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name())))
                .accountLocked(!accountNonLocked)
                .disabled(!enabled)
                .build();
    }

    @Transactional
    public User onPasswordLoginSuccess(String username) {
        User user = findByUsernameOrThrow(username);
        if (user.getFailedLoginAttempts() > 0 || user.getStatus() == UserStatus.LOCKED) {
            user.setFailedLoginAttempts(0);
            user.setLockedUntil(null);
            if (user.getStatus() == UserStatus.LOCKED) {
                user.setStatus(UserStatus.ACTIVE);
            }
            user = userRepository.save(user);
        }
        return user;
    }

    @Transactional
    public void onPasswordLoginFailure(String rawUsername,
                                       AuthenticationException exception,
                                       HttpServletRequest request) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        Optional<User> userOpt = username.isEmpty()
                ? Optional.empty()
                : userRepository.findByUsernameIgnoreCase(username);

        if (userOpt.isEmpty()) {
            auditLogService.record(null, username, "LOGIN_FAILED", "USER", null,
                    "Tài khoản không tồn tại", request);
            return;
        }

        User user = userOpt.get();
        if (exception instanceof BadCredentialsException) {
            int failures = user.getFailedLoginAttempts() + 1;
            user.setFailedLoginAttempts(failures);
            int maxFailures = appProperties.getOtp().getMaxLoginFailures();
            if (failures >= maxFailures) {
                user.setStatus(UserStatus.LOCKED);
                user.setLockedUntil(Instant.now().plusSeconds(appProperties.getOtp().getLockMinutes() * 60L));
                userRepository.save(user);
                auditLogService.record(user, user.getUsername(), "ACCOUNT_LOCKED", "USER",
                        String.valueOf(user.getId()),
                        "Khóa tạm thời do sai mật khẩu " + failures + " lần", request);
                return;
            }
            userRepository.save(user);
            auditLogService.record(user, user.getUsername(), "LOGIN_FAILED", "USER",
                    String.valueOf(user.getId()),
                    "Sai mật khẩu (lần " + failures + "/" + maxFailures + ")", request);
            return;
        }

        auditLogService.record(user, user.getUsername(), "LOGIN_REJECTED", "USER",
                String.valueOf(user.getId()),
                exception.getMessage(), request);
    }

    @Transactional(readOnly = true)
    public Optional<User> findByUsername(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        return userRepository.findByUsernameIgnoreCase(username.trim());
    }

    @Transactional(readOnly = true)
    public User findByUsernameOrThrow(String username) {
        return findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("Không tìm thấy người dùng: " + username));
    }

    private boolean isEffectivelyUnlocked(User user) {
        if (user.getStatus() != UserStatus.LOCKED) {
            return true;
        }
        return user.getLockedUntil() != null && !user.getLockedUntil().isAfter(Instant.now());
    }
}
