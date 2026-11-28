package com.exam.repository;

import com.exam.model.Incident;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface IncidentRepository extends JpaRepository<Incident, Long> {
    @Query("SELECT i FROM Incident i LEFT JOIN FETCH i.ticket t LEFT JOIN FETCH t.student WHERE i.roomSession.id = :roomSessionId ORDER BY i.createdAt DESC")
    List<Incident> findByRoomSessionIdOrderByCreatedAtDesc(@Param("roomSessionId") Long roomSessionId);

    @Query("SELECT i FROM Incident i LEFT JOIN FETCH i.ticket t LEFT JOIN FETCH t.student ORDER BY i.createdAt DESC")
    List<Incident> findAllByOrderByCreatedAtDesc();

    long countByRoomSessionId(Long roomSessionId);
}
