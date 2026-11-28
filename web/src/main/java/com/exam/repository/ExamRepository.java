package com.exam.repository;

import com.exam.model.Exam;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ExamRepository extends JpaRepository<Exam, Long> {
    Optional<Exam> findByExamCodeIgnoreCase(String examCode);
    boolean existsByExamCodeIgnoreCase(String examCode);
    List<Exam> findAllByOrderByStartDateDescIdDesc();
}
