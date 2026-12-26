package com.example.attendance.service;

import com.example.attendance.dto.ActivateAccountRequest;
import com.example.attendance.dto.TeacherCreateRequest;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.User;
import com.example.attendance.exception.DuplicateResourceException;
import com.example.attendance.repository.TeacherAssignmentRepository;
import com.example.attendance.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AccountActivationAndTeacherFlowTest {

    @Test
    void teacherCreationRequiresOtpRejectsDuplicatesAndSendsActivationLink() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        EmailOtpService otpService = mock(EmailOtpService.class);
        EmailService emailService = mock(EmailService.class);

        TeacherService teacherService = new TeacherService(
                userRepo, mock(TeacherAssignmentRepository.class), encoder, otpService, emailService, "http://localhost:5173/");

        TeacherCreateRequest req = new TeacherCreateRequest("Ada Lovelace", "ada@example.com", "CS");

        // Requires OTP verification.
        when(otpService.isEmailVerified("ada@example.com")).thenReturn(false);
        assertThrows(IllegalArgumentException.class, () -> teacherService.createTeacher(req));
        verify(userRepo, never()).save(any());

        // Rejects duplicate email.
        when(otpService.isEmailVerified("ada@example.com")).thenReturn(true);
        when(userRepo.existsByEmail("ada@example.com")).thenReturn(true);
        assertThrows(DuplicateResourceException.class, () -> teacherService.createTeacher(req));

        // Happy path saves disabled TEACHER, sends link, and consumes OTP verification.
        when(userRepo.existsByEmail("ada@example.com")).thenReturn(false);
        when(encoder.encode(anyString())).thenReturn("random-hashed-pw");

        String msg = teacherService.createTeacher(req);
        assertTrue(msg.contains("Teacher account created"));

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(userRepo).save(userCaptor.capture());
        User saved = userCaptor.getValue();
        assertEquals(Role.TEACHER, saved.getRole());
        assertFalse(saved.isEnabled());
        assertNotNull(saved.getActivationToken());
        assertEquals(64, saved.getActivationToken().length());
        assertTrue(saved.getActivationToken().matches("^[0-9a-f]{64}$"));
        assertNotNull(saved.getActivationTokenExpiry());
        assertTrue(saved.getActivationTokenExpiry().isAfter(Instant.now()));

        // Capture emailed body and verify it contains a raw token whose SHA-256 matches stored digest.
        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendEmail(
                eq("ada@example.com"),
                contains("Activate"),
                bodyCaptor.capture()
        );
        String body = bodyCaptor.getValue();
        int idx = body.indexOf("/activate-account?token=");
        assertTrue(idx >= 0);
        String rawToken = body.substring(idx + "/activate-account?token=".length()).split("\\s")[0];
        assertNotEquals(rawToken, saved.getActivationToken());
        assertEquals(AccountActivationService.hashToken(rawToken), saved.getActivationToken());
        verify(otpService).consumeEmailVerification("ada@example.com");
    }

    @Test
    void createTeacherRejectsMixedCaseLegacyDuplicateEmail() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        EmailOtpService otpService = mock(EmailOtpService.class);
        EmailService emailService = mock(EmailService.class);

        TeacherService teacherService = new TeacherService(
                userRepo, mock(TeacherAssignmentRepository.class), encoder, otpService, emailService, "http://localhost:5173/");

        User existingLegacy = new User();
        existingLegacy.setEmail("Legacy.Teacher@Example.com");
        existingLegacy.setRole(Role.TEACHER);

        when(otpService.isEmailVerified("legacy.teacher@example.com")).thenReturn(true);
        when(userRepo.existsByEmail("legacy.teacher@example.com")).thenReturn(false);
        when(userRepo.findByEmailIgnoreCase("legacy.teacher@example.com")).thenReturn(Optional.of(existingLegacy));

        assertThrows(
                DuplicateResourceException.class,
                () -> teacherService.createTeacher(
                        new TeacherCreateRequest("Legacy Teacher", "  LEGACY.TEACHER@Example.com  ", "CSE"))
        );
        verify(userRepo, never()).save(any());
        verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
    }

    @Test
    void accountActivationHandlesValidInvalidExpiredAndAlreadyActivatedTokens() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        AccountActivationService service = new AccountActivationService(userRepo, encoder);

        // Blank or null token fails safely without querying DB.
        assertThrows(
                IllegalArgumentException.class,
                () -> service.activateAccount(new ActivateAccountRequest("   ", "StrongPass123"))
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> service.activateAccount(new ActivateAccountRequest(null, "StrongPass123"))
        );
        verify(userRepo, never()).findByActivationToken(anyString());

        // Invalid or already-used token (looked up by SHA-256 digest only).
        String missingHash = AccountActivationService.hashToken("missing-token");
        when(userRepo.findByActivationToken(missingHash)).thenReturn(Optional.empty());
        IllegalArgumentException invalid = assertThrows(
                IllegalArgumentException.class,
                () -> service.activateAccount(new ActivateAccountRequest("missing-token", "StrongPass123"))
        );
        assertTrue(invalid.getMessage().toLowerCase().contains("invalid"));

        // Expired token.
        User expired = new User();
        expired.setEnabled(false);
        String expiredHash = AccountActivationService.hashToken("expired-token");
        expired.setActivationToken(expiredHash);
        expired.setActivationTokenExpiry(Instant.now().minusSeconds(60));
        when(userRepo.findByActivationToken(expiredHash)).thenReturn(Optional.of(expired));
        IllegalArgumentException expiredErr = assertThrows(
                IllegalArgumentException.class,
                () -> service.activateAccount(new ActivateAccountRequest("expired-token", "StrongPass123"))
        );
        assertTrue(expiredErr.getMessage().toLowerCase().contains("expired"));

        // Already-activated account.
        User alreadyActive = new User();
        alreadyActive.setEnabled(true);
        String activeHash = AccountActivationService.hashToken("active-token");
        alreadyActive.setActivationToken(activeHash);
        alreadyActive.setActivationTokenExpiry(Instant.now().plusSeconds(3600));
        when(userRepo.findByActivationToken(activeHash)).thenReturn(Optional.of(alreadyActive));
        IllegalArgumentException activeErr = assertThrows(
                IllegalArgumentException.class,
                () -> service.activateAccount(new ActivateAccountRequest("active-token", "StrongPass123"))
        );
        assertTrue(activeErr.getMessage().toLowerCase().contains("already activated"));

        // Valid token enables user, encodes password, and clears token & expiry.
        User pending = new User();
        pending.setEnabled(false);
        String validHash = AccountActivationService.hashToken("valid-token");
        pending.setActivationToken(validHash);
        pending.setActivationTokenExpiry(Instant.now().plusSeconds(3600));
        when(userRepo.findByActivationToken(validHash)).thenReturn(Optional.of(pending));
        when(encoder.encode("StrongPass123")).thenReturn("encoded-strong-pw");

        String result = service.activateAccount(new ActivateAccountRequest("valid-token", "StrongPass123"));
        assertTrue(result.toLowerCase().contains("activated"));
        assertTrue(pending.isEnabled());
        assertEquals("encoded-strong-pw", pending.getPassword());
        assertNull(pending.getActivationToken());
        assertNull(pending.getActivationTokenExpiry());
        verify(userRepo).save(pending);
        verify(userRepo, never()).findByActivationToken("valid-token");
    }
}
