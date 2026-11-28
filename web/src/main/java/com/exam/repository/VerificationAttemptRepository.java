package com.exam.repository;

import com.exam.model.VerificationAttempt;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface VerificationAttemptRepository extends JpaRepository<VerificationAttempt, Long> {
    List<VerificationAttempt> findTop20ByRoomSessionIdOrderByCreatedAtDesc(Long roomSessionId);
    List<VerificationAttempt> findByTicketIdOrderByCreatedAtDesc(Long ticketId);
}
