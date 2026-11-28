package com.exam.repository;

import com.exam.model.Student;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface StudentRepository extends JpaRepository<Student, Long> {
    Optional<Student> findByStudentCodeIgnoreCase(String studentCode);
    Optional<Student> findByUserUsernameIgnoreCase(String username);
    boolean existsByStudentCodeIgnoreCase(String studentCode);

    @Query("""
            SELECT s FROM Student s JOIN s.user u
            WHERE (:q IS NULL OR :q = ''
               OR UPPER(s.studentCode) LIKE UPPER(CONCAT('%', :q, '%'))
               OR UPPER(u.fullName) LIKE UPPER(CONCAT('%', :q, '%'))
               OR UPPER(COALESCE(s.className, '')) LIKE UPPER(CONCAT('%', :q, '%')))
            ORDER BY s.studentCode ASC
            """)
    List<Student> search(@Param("q") String keyword);
}
