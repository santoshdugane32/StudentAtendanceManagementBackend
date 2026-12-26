package com.example.attendance.controller;

import com.example.attendance.dto.TeacherAssignmentRequest;
import com.example.attendance.dto.TeacherAssignmentResponse;
import com.example.attendance.dto.TeacherCreateRequest;
import com.example.attendance.dto.TeacherSummaryResponse;
import com.example.attendance.service.TeacherService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/teachers")
public class TeacherController {

    private final TeacherService teacherService;

    public TeacherController(TeacherService teacherService) {
        this.teacherService = teacherService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, String> createTeacher(
            @Valid @RequestBody TeacherCreateRequest request) {

        String message = teacherService.createTeacher(request);

        return Map.of("message", message);
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public List<TeacherSummaryResponse> listTeachers() {
        return teacherService.listTeachers();
    }

    @GetMapping("/me")
    @PreAuthorize("hasRole('TEACHER')")
    public TeacherSummaryResponse getCurrentTeacher(Authentication authentication) {
        String email = authentication == null ? null : authentication.getName();
        return teacherService.getCurrentTeacherProfile(email);
    }

    @GetMapping("/{teacherId}/assignments")
    @PreAuthorize("hasRole('ADMIN')")
    public List<TeacherAssignmentResponse> getTeacherAssignments(
            @PathVariable Long teacherId) {
        return teacherService.getAssignmentsForTeacher(teacherId);
    }

    @PutMapping("/{teacherId}/assignments")
    @PreAuthorize("hasRole('ADMIN')")
    public List<TeacherAssignmentResponse> replaceTeacherAssignments(
            @PathVariable Long teacherId,
            @RequestBody List<@Valid TeacherAssignmentRequest> assignments) {
        return teacherService.replaceAssignments(teacherId, assignments);
    }
}