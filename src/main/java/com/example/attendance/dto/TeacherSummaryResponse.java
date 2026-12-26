package com.example.attendance.dto;

import java.util.List;

public record TeacherSummaryResponse(
        Long id,
        String name,
        String email,
        boolean enabled,
        List<TeacherAssignmentResponse> assignments
) {}
