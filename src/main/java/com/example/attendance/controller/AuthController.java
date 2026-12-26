
package com.example.attendance.controller;

import com.example.attendance.dto.ActivateAccountRequest;
import com.example.attendance.dto.LoginRequest;
import com.example.attendance.service.AccountActivationService;
import com.example.attendance.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final AccountActivationService activationService;

    public AuthController(
            AuthService authService,
            AccountActivationService activationService) {
        this.authService = authService;
        this.activationService = activationService;
    }

    @PostMapping("/login")
    public ResponseEntity<String> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest) {

        // Uses the direct socket remote address; do NOT trust arbitrary
        // X-Forwarded-For headers unless a trusted reverse proxy is configured
        // via Spring's server.forward-headers-strategy.
        String clientIp = httpRequest == null ? null : httpRequest.getRemoteAddr();
        return ResponseEntity.ok(authService.login(request, clientIp));
    }

    @PostMapping("/activate")
    public ResponseEntity<Map<String, String>> activate(
            @Valid @RequestBody ActivateAccountRequest request) {

        String message = activationService.activateAccount(request);

        return ResponseEntity.ok(Map.of("message", message));
    }

    @PostMapping("/users/{userId}/resend-activation")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, String>> resendActivation(
            @PathVariable Long userId) {

        String message = activationService.resendActivationEmail(userId);

        return ResponseEntity.ok(Map.of("message", message));
    }
}
