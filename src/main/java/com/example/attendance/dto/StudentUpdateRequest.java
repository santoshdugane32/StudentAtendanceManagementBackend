package com.example.attendance.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Allowed administrator updates for an existing student profile.
 * Protected fields (id, rollNumber, emailVerified, credentials, face data)
 * are intentionally excluded to prevent mass-assignment.
 */
public record StudentUpdateRequest(
        @NotBlank(message = "Student name is required")
        @Size(max = 150, message = "Student name cannot exceed 150 characters")
        String fullName,

        @NotBlank(message = "Email is required")
        @Email(message = "Enter a valid email")
        @Size(max = 254, message = "Email cannot exceed 254 characters")
        String email,

        @Size(max = 100, message = "Department cannot exceed 100 characters")
        String department,

        @Size(max = 50, message = "Year cannot exceed 50 characters")
        String year,

        @Size(max = 50, message = "Section cannot exceed 50 characters")
        String section,

        Boolean active
) {
}
