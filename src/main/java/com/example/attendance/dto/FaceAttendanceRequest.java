
package com.example.attendance.dto;

import jakarta.validation.constraints.NotNull;

public record FaceAttendanceRequest(
        @NotNull(message = "Student ID is required")
        Long studentId
) {
}
