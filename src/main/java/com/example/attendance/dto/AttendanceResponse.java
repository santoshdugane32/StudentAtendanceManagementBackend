package com.example.attendance.dto;

import com.example.attendance.entity.AttendanceStatus;

import java.time.LocalDate;
import java.time.LocalDateTime;

public record AttendanceResponse(
        Long id,
        Long studentId,
        String studentName,
        LocalDate date,
        AttendanceStatus status,
        LocalDateTime markedAt
) {
}
