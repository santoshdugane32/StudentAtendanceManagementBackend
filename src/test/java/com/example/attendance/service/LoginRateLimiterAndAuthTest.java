package com.example.attendance.service;

import com.example.attendance.controller.AuthController;
import com.example.attendance.dto.LoginRequest;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.User;
import com.example.attendance.exception.GlobalExceptionHandler;
import com.example.attendance.exception.TooManyRequestsException;
import com.example.attendance.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LoginRateLimiterAndAuthTest {

    @Test
    void repeatedFailuresBlockIpEmailWithoutLockingOutOtherIpAndRecoverAfterCooldown() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-26T01:00:00Z"));
        LoginRateLimiterService limiter = new LoginRateLimiterService(
                5, 20, 20, Duration.ofMinutes(15), Duration.ofMinutes(15), clock);

        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtService jwtService = mock(JwtService.class);

        User user = new User();
        user.setEmail("user@example.com");
        user.setPassword("hashed");
        user.setRole(Role.TEACHER);
        user.setEnabled(true);

        when(userRepo.findByEmail("user@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches("wrong", "hashed")).thenReturn(false);
        when(encoder.matches("correct", "hashed")).thenReturn(true);
        when(jwtService.generateToken("user@example.com", "TEACHER")).thenReturn("jwt-token");

        AuthService authService = new AuthService(userRepo, encoder, jwtService, limiter);

        // 5 failed attempts from attacker IP trigger cooldown on (attackerIP, email).
        for (int i = 0; i < 5; i++) {
            assertThrows(
                    BadCredentialsException.class,
                    () -> authService.login(new LoginRequest("user@example.com", "wrong"), "198.51.100.10")
            );
        }

        // 6th attempt from attacker IP is rate-limited even with correct password.
        assertThrows(
                TooManyRequestsException.class,
                () -> authService.login(new LoginRequest("user@example.com", "correct"), "198.51.100.10")
        );

        // Legitimate user on a DIFFERENT IP can still log in immediately (no DoS lockout).
        assertEquals(
                "jwt-token",
                authService.login(new LoginRequest("user@example.com", "correct"), "203.0.113.5")
        );

        // After cooldown expires, attacker IP can attempt again and succeeds with valid password.
        clock.advance(Duration.ofMinutes(16));
        assertEquals(
                "jwt-token",
                authService.login(new LoginRequest("user@example.com", "correct"), "198.51.100.10")
        );
    }

    @Test
    void ipSprayLimitBlocksAttackerAcrossManyEmailsWithoutEnumeratingAccounts() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-26T02:00:00Z"));
        LoginRateLimiterService limiter = new LoginRateLimiterService(
                5, 6, 20, Duration.ofMinutes(15), Duration.ofMinutes(15), clock);

        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtService jwtService = mock(JwtService.class);

        when(userRepo.findByEmail(anyString())).thenReturn(Optional.empty());
        when(encoder.matches(anyString(), any())).thenReturn(false);

        AuthService authService = new AuthService(userRepo, encoder, jwtService, limiter);

        // 6 distinct missing emails from same IP trigger IP-wide limit.
        for (int i = 0; i < 6; i++) {
            String email = "probe" + i + "@example.com";
            BadCredentialsException ex = assertThrows(
                    BadCredentialsException.class,
                    () -> authService.login(new LoginRequest(email, "guess"), "198.51.100.25")
            );
            assertEquals("Invalid email or password", ex.getMessage());
        }

        TooManyRequestsException blocked = assertThrows(
                TooManyRequestsException.class,
                () -> authService.login(new LoginRequest("other@example.com", "guess"), "198.51.100.25")
        );
        assertEquals("Too many login attempts. Please try again later.", blocked.getMessage());

        // Recovers after cooldown.
        clock.advance(Duration.ofMinutes(16));
        assertThrows(
                BadCredentialsException.class,
                () -> authService.login(new LoginRequest("other@example.com", "guess"), "198.51.100.25")
        );
    }

    @Test
    void successfulLoginResetsIpEmailFailureCounter() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-26T03:00:00Z"));
        LoginRateLimiterService limiter = new LoginRateLimiterService(
                5, 20, 20, Duration.ofMinutes(15), Duration.ofMinutes(15), clock);

        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtService jwtService = mock(JwtService.class);

        User user = new User();
        user.setEmail("student@example.com");
        user.setPassword("hashed");
        user.setRole(Role.STUDENT);
        user.setEnabled(true);

        when(userRepo.findByEmail("student@example.com")).thenReturn(Optional.of(user));
        when(encoder.matches("wrong", "hashed")).thenReturn(false);
        when(encoder.matches("good", "hashed")).thenReturn(true);
        when(jwtService.generateToken("student@example.com", "STUDENT")).thenReturn("student-jwt");

        AuthService authService = new AuthService(userRepo, encoder, jwtService, limiter);

        for (int i = 0; i < 4; i++) {
            assertThrows(
                    BadCredentialsException.class,
                    () -> authService.login(new LoginRequest("student@example.com", "wrong"), "10.0.0.5")
            );
        }

        // Valid login clears the (IP, email) counter.
        assertEquals(
                "student-jwt",
                authService.login(new LoginRequest("student@example.com", "good"), "10.0.0.5")
        );
        assertEquals(0, limiter.getTrackedIpEmailCount());

        // Another 4 typos still do not lock out immediately.
        for (int i = 0; i < 4; i++) {
            assertThrows(
                    BadCredentialsException.class,
                    () -> authService.login(new LoginRequest("student@example.com", "wrong"), "10.0.0.5")
            );
        }
    }

    @Test
    void loginEndpointReturnsStandardized429AndIgnoresSpoofedForwardedForHeader() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-26T04:00:00Z"));
        LoginRateLimiterService limiter = new LoginRateLimiterService(
                2, 20, 20, Duration.ofMinutes(15), Duration.ofMinutes(15), clock);

        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtService jwtService = mock(JwtService.class);
        when(userRepo.findByEmail("target@example.com")).thenReturn(Optional.empty());
        when(encoder.matches(anyString(), any())).thenReturn(false);

        AuthService authService = new AuthService(userRepo, encoder, jwtService, limiter);
        AccountActivationService activationService = mock(AccountActivationService.class);
        AuthController controller = new AuthController(authService, activationService);

        MockMvc mockMvc = MockMvcBuilders
                .standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        String body = "{\"email\":\"target@example.com\",\"password\":\"wrong\"}";

        // Attempt 1 & 2 with DIFFERENT spoofed X-Forwarded-For values still share remoteAddr.
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For", "1.2.3.4")
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For", "5.6.7.8")
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        // Attempt 3 MUST be 429 even with another spoofed X-Forwarded-For header.
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For", "9.9.9.9")
                        .content(body))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.message").value("Too many login attempts. Please try again later."));
    }

    static class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant initial) {
            this.current = initial;
        }

        void advance(Duration duration) {
            this.current = this.current.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
