
package com.example.attendance.controller;

import com.example.attendance.entity.AttendanceSettings;
import com.example.attendance.service.AttendanceSettingsService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalTime;
import java.util.Map;

@RestController
@RequestMapping("/api/settings")
@RequiredArgsConstructor
public class AttendanceSettingsController {

    private final AttendanceSettingsService settingsService;

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<AttendanceSettings> getSettings() {
        return ResponseEntity.ok(
                settingsService.getSettings()
        );
    }

    @PutMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<AttendanceSettings> updateSettings(
            @Valid @RequestBody SettingsRequest request) {

        if (request == null) {
            throw new IllegalArgumentException(
                    "Settings request cannot be empty"
            );
        }

        AttendanceSettings updated =
                settingsService.updateSettings(
                        request.closingTime(),
                        request.workingDays(),
                        request.notificationsEnabled()
                );

        return ResponseEntity.ok(updated);
    }

    public record SettingsRequest(
            @NotNull(message = "Closing time is required")
            @DateTimeFormat(iso = DateTimeFormat.ISO.TIME)
            LocalTime closingTime,
            @NotBlank(message = "Select at least one working day")
            @Size(max = 100, message = "Working days must not exceed 100 characters")
            String workingDays,
            boolean notificationsEnabled
    ) {
    }
}
