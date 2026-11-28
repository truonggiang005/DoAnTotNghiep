package com.exam.repository;

import com.exam.model.ExamShift;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ExamShiftRepository extends JpaRepository<ExamShift, Long> {
    List<ExamShift> findByExamIdOrderByExamDateAscStartTimeAsc(Long examId);
    boolean existsByExamIdAndShiftCodeIgnoreCase(Long examId, String shiftCode);
    long countByExamId(Long examId);
    long countBySubjectId(Long subjectId);
}
