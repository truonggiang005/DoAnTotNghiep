package com.exam.repository;

import com.exam.model.ExamRegistration;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ExamRegistrationRepository extends JpaRepository<ExamRegistration, Long> {
    List<ExamRegistration> findByExamIdOrderBySubjectSubjectCodeAscStudentStudentCodeAsc(Long examId);
    boolean existsByExamIdAndSubjectIdAndStudentId(Long examId, Long subjectId, Long studentId);
    long countByExamId(Long examId);
    long countBySubjectId(Long subjectId);
}
