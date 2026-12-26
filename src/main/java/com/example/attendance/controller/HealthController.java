package com.example.attendance.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Minimal unauthenticated liveness endpoint for deployment smoke checks.
 *
 * <p>Confirms only that the Spring Boot HTTP application is responding. It does
 * NOT verify database, face-recognition service, or SMTP readiness, and it
 * intentionally exposes no configuration, credentials, or internal state.
 */
@RestController
public class HealthController {

    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        return ResponseEntity.ok(Map.of("status", "UP"));
    }
}
