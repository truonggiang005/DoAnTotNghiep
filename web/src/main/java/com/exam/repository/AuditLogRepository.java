package com.exam.repository;

import com.exam.model.AuditLog;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {

    @Query("""
            SELECT a FROM AuditLog a
            WHERE (:action IS NULL OR :action = '' OR UPPER(a.action) LIKE UPPER(CONCAT('%', :action, '%')))
              AND (:username IS NULL OR :username = '' OR UPPER(a.actorUsername) LIKE UPPER(CONCAT('%', :username, '%')))
            ORDER BY a.createdAt DESC
            """)
    List<AuditLog> searchLogs(@Param("action") String action,
                              @Param("username") String username,
                              Pageable pageable);
}
