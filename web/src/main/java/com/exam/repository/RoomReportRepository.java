package com.exam.repository;

import com.exam.model.RoomReport;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RoomReportRepository extends JpaRepository<RoomReport, Long> {
    Optional<RoomReport> findByRoomSessionId(Long roomSessionId);
    List<RoomReport> findByRoomSessionShiftExamIdOrderByRoomSessionShiftExamDateDescRoomSessionRoomRoomCodeAsc(Long examId);
    List<RoomReport> findAllByOrderByRoomSessionShiftExamDateDescRoomSessionRoomRoomCodeAsc();
}
