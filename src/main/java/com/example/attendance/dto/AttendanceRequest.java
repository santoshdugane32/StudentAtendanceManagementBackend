
package com.example.attendance.dto;

import com.example.attendance.entity.AttendanceStatus;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

public record AttendanceRequest(

        @NotNull(message = "Student ID is required")
        Long studentId,

        @NotNull(message = "Attendance date is required")
        LocalDate date,

        @NotNull(message = "Attendance status is required")
        AttendanceStatus status

) {
}
