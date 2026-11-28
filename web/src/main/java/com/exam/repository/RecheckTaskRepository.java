package com.exam.repository;

import com.exam.model.RecheckStatus;
import com.exam.model.RecheckTask;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RecheckTaskRepository extends JpaRepository<RecheckTask, Long> {
    List<RecheckTask> findByRoomSessionIdOrderBySelectedAtDesc(Long roomSessionId);
    boolean existsByTicketIdAndStatus(Long ticketId, RecheckStatus status);
    long countByRoomSessionId(Long roomSessionId);
}
