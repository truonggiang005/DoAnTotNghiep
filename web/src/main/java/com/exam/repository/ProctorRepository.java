package com.exam.repository;

import com.exam.model.Proctor;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ProctorRepository extends JpaRepository<Proctor, Long> {
    Optional<Proctor> findByProctorCodeIgnoreCase(String proctorCode);
    Optional<Proctor> findByUserUsernameIgnoreCase(String username);
    boolean existsByProctorCodeIgnoreCase(String proctorCode);

    @Query("""
            SELECT p FROM Proctor p JOIN p.user u
            WHERE (:q IS NULL OR :q = ''
               OR UPPER(p.proctorCode) LIKE UPPER(CONCAT('%', :q, '%'))
               OR UPPER(u.fullName) LIKE UPPER(CONCAT('%', :q, '%'))
               OR UPPER(COALESCE(p.department, '')) LIKE UPPER(CONCAT('%', :q, '%')))
            ORDER BY p.proctorCode ASC
            """)
    List<Proctor> search(@Param("q") String keyword);
}
