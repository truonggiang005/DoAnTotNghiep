package com.exam.repository;

import com.exam.model.ExamTicket;
import com.exam.model.TicketStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ExamTicketRepository extends JpaRepository<ExamTicket, Long> {
    Optional<ExamTicket> findByTicketUuid(String ticketUuid);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM ExamTicket t WHERE t.id = :id")
    Optional<ExamTicket> findByIdForUpdate(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM ExamTicket t WHERE t.activeSessionToken = :token")
    Optional<ExamTicket> findByActiveSessionTokenForUpdate(@Param("token") String token);

    List<ExamTicket> findByStudentIdOrderByIssuedAtDesc(Long studentId);

    List<ExamTicket> findByRoomSessionShiftExamIdOrderByIssuedAtDesc(Long examId);

    List<ExamTicket> findByRoomSessionIdOrderBySeatNumberAscIdAsc(Long roomSessionId);

    long countByRoomSessionIdAndStatusNot(Long roomSessionId, TicketStatus excludedStatus);

    @Query("""
            SELECT COUNT(t) > 0 FROM ExamTicket t
            WHERE t.student.id = :studentId
              AND t.roomSession.shift.id = :shiftId
              AND t.status NOT IN :inactiveStatuses
            """)
    boolean existsActiveTicketForStudentAndShift(@Param("studentId") Long studentId,
                                                 @Param("shiftId") Long shiftId,
                                                 @Param("inactiveStatuses") Collection<TicketStatus> inactiveStatuses);

    @Query("""
            SELECT COUNT(t) > 0 FROM ExamTicket t
            WHERE t.registration.id = :registrationId
              AND t.status NOT IN :inactiveStatuses
            """)
    boolean existsActiveTicketForRegistration(@Param("registrationId") Long registrationId,
                                              @Param("inactiveStatuses") Collection<TicketStatus> inactiveStatuses);
}
