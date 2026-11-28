package com.exam.repository;

import com.exam.model.ExamRoomSession;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExamRoomSessionRepository extends JpaRepository<ExamRoomSession, Long> {
    Optional<ExamRoomSession> findByShiftIdAndRoomId(Long shiftId, Long roomId);
    List<ExamRoomSession> findByShiftExamIdOrderByShiftExamDateAscShiftStartTimeAscRoomRoomCodeAsc(Long examId);
    List<ExamRoomSession> findAllByOrderByShiftExamDateDescShiftStartTimeAscRoomRoomCodeAsc();
}
