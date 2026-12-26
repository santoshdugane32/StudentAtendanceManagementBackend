package com.example.attendance.service;

import com.example.attendance.dto.ActivateAccountRequest;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.User;
import com.example.attendance.exception.ResourceNotFoundException;
import com.example.attendance.exception.TooManyRequestsException;
import com.example.attendance.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Slf4j
@Service
public class AccountActivationService {

    static final long ACTIVATION_TTL_SECONDS = 24L * 60 * 60;
    static final Duration RESEND_COOLDOWN = Duration.ofSeconds(60);

    private static final int TOKEN_BYTE_LENGTH = 32;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;
    private final String frontendUrl;
    private final Clock clock;

    // Single-instance in-memory resend cooldown per user ID (matches EmailOtpService).
    private final ConcurrentMap<Long, Instant> lastResendByUserId = new ConcurrentHashMap<>();

    public AccountActivationService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder) {
        this(userRepository, passwordEncoder, null, "http://localhost:5173", Clock.systemUTC());
    }

    @Autowired
    public AccountActivationService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            EmailService emailService,
            @Value("${app.frontend-url:http://localhost:5173}") String frontendUrl) {
        this(userRepository, passwordEncoder, emailService, frontendUrl, Clock.systemUTC());
    }

    public AccountActivationService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            EmailService emailService,
            String frontendUrl,
            Clock clock) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.emailService = emailService;
        this.frontendUrl = frontendUrl == null ? "" : frontendUrl;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * Generates a cryptographically secure URL-safe activation token (256 bits).
     * Send the raw token only in the activation email; persist only hashToken(rawToken).
     */
    public static String generateRawToken() {
        byte[] bytes = new byte[TOKEN_BYTE_LENGTH];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * Returns the lowercase hex SHA-256 digest (64 chars) of the supplied token.
     */
    public static String hashToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new IllegalArgumentException("Invalid or already used activation link.");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(rawToken.trim().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm is unavailable", ex);
        }
    }

    @Transactional
    public String activateAccount(ActivateAccountRequest request) {
        if (request == null || request.token() == null || request.token().isBlank()) {
            throw new IllegalArgumentException(
                    "Invalid or already used activation link."
            );
        }

        String tokenHash = hashToken(request.token());

        User user = userRepository
                .findByActivationToken(tokenHash)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Invalid or already used activation link."
                ));

        Instant now = clock.instant();
        if (user.getActivationTokenExpiry() == null
                || !now.isBefore(user.getActivationTokenExpiry())) {
            throw new IllegalArgumentException(
                    "Activation link has expired. Contact your administrator."
            );
        }

        if (user.isEnabled()) {
            throw new IllegalArgumentException(
                    "This account is already activated."
            );
        }

        user.setPassword(
                passwordEncoder.encode(request.password())
        );

        user.setEnabled(true);
        user.setActivationToken(null);
        user.setActivationTokenExpiry(null);

        userRepository.save(user);

        return "Account activated successfully. You can now log in.";
    }

    /**
     * Issues a fresh 24-hour SHA-256-hashed activation token for an existing
     * unactivated TEACHER or STUDENT account, invalidating any prior token
     * (including legacy plaintext tokens). Rolls back automatically on email failure.
     */
    @Transactional
    public String resendActivationEmail(Long userId) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("User ID must be a positive integer.");
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));

        if (user.getRole() != Role.TEACHER && user.getRole() != Role.STUDENT) {
            throw new IllegalArgumentException(
                    "Activation recovery is only supported for teacher and student accounts."
            );
        }

        if (user.isEnabled()) {
            throw new IllegalArgumentException("This account is already activated.");
        }

        if (emailService == null) {
            throw new IllegalStateException("Email service is not configured.");
        }

        Instant now = clock.instant();
        enforceResendCooldown(userId, now);

        String rawToken = generateRawToken();
        String tokenHash = hashToken(rawToken);
        Instant expiry = now.plusSeconds(ACTIVATION_TTL_SECONDS);

        // Update only activation token & expiry; preserve all other user fields.
        user.setActivationToken(tokenHash);
        user.setActivationTokenExpiry(expiry);
        userRepository.saveAndFlush(user);

        lastResendByUserId.put(userId, now);

        String activationLink =
                frontendUrl.replaceAll("/+$", "")
                        + "/activate-account?token=" + rawToken;

        String roleLabel = user.getRole() == Role.TEACHER ? "teacher" : "student";
        String subject = user.getRole() == Role.TEACHER
                ? "AttendEase - Activate Your Teacher Account"
                : "AttendEase - Activate Your Student Account";
        String emailBody =
                "Hello " + user.getName() + ",\n\n"
                        + "A new activation link has been issued for your AttendEase "
                        + roleLabel + " account.\n\n"
                        + "Open the following link to set your password:\n"
                        + activationLink + "\n\n"
                        + "This link expires in 24 hours and can be used only once.\n"
                        + "Any previous activation link is no longer valid.\n"
                        + "If you were not expecting this email, please contact your administrator.";

        try {
            emailService.sendEmail(user.getEmail(), subject, emailBody);
        } catch (RuntimeException ex) {
            lastResendByUserId.remove(userId, now);
            throw ex;
        }

        log.info("Resent activation link for userId={} (role={})", user.getId(), user.getRole());
        return "A new activation link has been sent to the user's email.";
    }

    private void enforceResendCooldown(Long userId, Instant now) {
        Instant previous = lastResendByUserId.get(userId);
        if (previous != null && Duration.between(previous, now).compareTo(RESEND_COOLDOWN) < 0) {
            throw new TooManyRequestsException(
                    "Please wait before resending another activation link."
            );
        }
    }
}
