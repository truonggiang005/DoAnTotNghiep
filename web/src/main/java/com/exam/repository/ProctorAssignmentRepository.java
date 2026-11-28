package com.exam.repository;

import com.exam.model.ProctorAssignment;
import com.exam.model.ProctorCheckinStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ProctorAssignmentRepository extends JpaRepository<ProctorAssignment, Long> {
    Optional<ProctorAssignment> findByRoomSessionIdAndProctorId(Long roomSessionId, Long proctorId);
    List<ProctorAssignment> findByProctorIdOrderByRoomSessionShiftExamDateDescRoomSessionShiftStartTimeAsc(Long proctorId);
    List<ProctorAssignment> findByProctorIdAndCheckinStatusIn(Long proctorId, Collection<ProctorCheckinStatus> statuses);
    List<ProctorAssignment> findByCheckinStatusIn(Collection<ProctorCheckinStatus> statuses);
    List<ProctorAssignment> findByRoomSessionIdOrderByRoleInRoomAscIdAsc(Long roomSessionId);
    List<ProctorAssignment> findByRoomSessionShiftExamIdOrderByRoomSessionShiftExamDateAscRoomSessionRoomRoomCodeAsc(Long examId);
}
