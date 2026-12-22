
package com.example.attendance.controller;

import com.example.attendance.entity.AttendanceSettings;
import com.example.attendance.service.AttendanceSettingsService;

import lombok.RequiredArgsConstructor;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalTime;
import java.util.Map;

@RestController
@RequestMapping("/api/settings")
@RequiredArgsConstructor
public class AttendanceSettingsController {

    private final AttendanceSettingsService settingsService;

    @GetMapping
    public ResponseEntity<AttendanceSettings> getSettings() {
        return ResponseEntity.ok(
                settingsService.getSettings()
        );
    }

    @PutMapping
    public ResponseEntity<AttendanceSettings> updateSettings(
            @RequestBody SettingsRequest request) {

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
            @DateTimeFormat(iso = DateTimeFormat.ISO.TIME)
            LocalTime closingTime,
            String workingDays,
            boolean notificationsEnabled
    ) {
    }
}
