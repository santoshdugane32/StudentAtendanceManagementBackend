package com.example.attendance.controller;

import com.example.attendance.dto.TeacherCreateRequest;
import com.example.attendance.service.TeacherService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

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
}