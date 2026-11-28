package com.exam.service;

import com.exam.model.AuditLog;
import com.exam.model.User;
import com.exam.repository.AuditLogRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class AuditLogService {

    private final AuditLogRepository auditLogRepository;

    public AuditLogService(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(User actor,
                       String usernameFallback,
                       String action,
                       String targetType,
                       String targetId,
                       String detail,
                       HttpServletRequest request) {
        AuditLog log = new AuditLog();
        if (actor != null) {
            log.setActorUserId(actor.getId());
            log.setActorUsername(actor.getUsername());
            log.setActorRole(actor.getRole().name());
        } else {
            log.setActorUsername(usernameFallback);
            log.setActorRole("ANONYMOUS");
        }
        log.setAction(action);
        log.setTargetType(targetType);
        log.setTargetId(targetId);
        log.setDetail(detail);
        if (request != null) {
            log.setIpAddress(extractClientIp(request));
            String ua = request.getHeader("User-Agent");
            if (ua != null && ua.length() > 500) {
                ua = ua.substring(0, 500);
            }
            log.setUserAgent(ua);
        }
        auditLogRepository.save(log);
    }

    @Transactional(readOnly = true)
    public List<AuditLog> findRecentLogs(String actionFilter, String usernameFilter) {
        return auditLogRepository.searchLogs(
                actionFilter == null ? null : actionFilter.trim(),
                usernameFilter == null ? null : usernameFilter.trim(),
                PageRequest.of(0, 100)
        );
    }

    private String extractClientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
