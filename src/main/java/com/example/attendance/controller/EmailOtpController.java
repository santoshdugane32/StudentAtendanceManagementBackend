package com.example.attendance.controller;

import com.example.attendance.service.EmailOtpService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/email-verification")
@RequiredArgsConstructor
public class EmailOtpController {

    private final EmailOtpService emailOtpService;

    @PostMapping("/send-otp")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, String>> sendOtp(
            @Valid @RequestBody SendOtpRequest request) {

        emailOtpService.sendOtp(request.email());

        return ResponseEntity.ok(Map.of(
                "message",
                "OTP sent successfully. Check your email."
        ));
    }

    @PostMapping("/verify-otp")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, String>> verifyOtp(
            @Valid @RequestBody VerifyOtpRequest request) {

        boolean verified = emailOtpService.verifyOtp(
                request.email(),
                request.otp()
        );

        if (!verified) {
            throw new IllegalArgumentException(
                    "Invalid or expired OTP. Request a new OTP if necessary."
            );
        }

        return ResponseEntity.ok(Map.of(
                "message",
                "Email verified successfully."
        ));
    }

    public record SendOtpRequest(
            @NotBlank @Email String email
    ) {}

    public record VerifyOtpRequest(
            @NotBlank @Email String email,
            @NotBlank String otp
    ) {}
}
