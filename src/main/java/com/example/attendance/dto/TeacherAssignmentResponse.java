package com.example.attendance.dto;

public record TeacherAssignmentResponse(
        Long id,
        String department,
        String year,
        String section
) {}
