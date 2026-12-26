package com.example.attendance.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record TeacherAssignmentRequest(

        @NotBlank(message = "Department is required")
        @Size(max = 100, message = "Department cannot exceed 100 characters")
        String department,

        @NotBlank(message = "Year is required")
        @Size(max = 50, message = "Year cannot exceed 50 characters")
        String year,

        @NotBlank(message = "Section is required")
        @Size(max = 20, message = "Section cannot exceed 20 characters")
        String section

) {}
