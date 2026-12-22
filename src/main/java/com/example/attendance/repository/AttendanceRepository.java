
package com.example.attendance.repository;

import com.example.attendance.entity.Attendance;
import com.example.attendance.entity.AttendanceStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.List;

public interface AttendanceRepository
        extends JpaRepository<Attendance, Long> {

    boolean existsByStudent_IdAndDate(
            Long studentId, LocalDate date);

    boolean existsByStudent_IdAndDateAndIdNot(
            Long studentId, LocalDate date, Long id);

    List<Attendance> findByStudent_IdOrderByDateDesc(
            Long studentId);

    List<Attendance> findByDateOrderByStudent_IdAsc(
            LocalDate date);
    long countByDateAndStatus(
            LocalDate date,
            AttendanceStatus status
    );
}
