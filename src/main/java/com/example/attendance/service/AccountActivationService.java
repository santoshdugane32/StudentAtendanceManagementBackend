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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Service
public class AccountActivationService {

    static final long ACTIVATION_TTL_SECONDS = 24L * 60 * 60;
    static final Duration RESEND_COOLDOWN = Duration.ofSeconds(60);
    static final int PRUNE_THRESHOLD = 1_000;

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
        pruneExpiredCooldowns(now);
        Instant previousResend = reserveCooldown(userId, now);

        AtomicBoolean released = new AtomicBoolean(false);
        Runnable releaseReservation = () -> {
            if (released.compareAndSet(false, true)) {
                restoreCooldown(userId, now, previousResend);
            }
        };

        try {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status == TransactionSynchronization.STATUS_ROLLED_BACK) {
                            releaseReservation.run();
                        }
                    }
                });
            }

            String rawToken = generateRawToken();
            String tokenHash = hashToken(rawToken);
            Instant expiry = now.plusSeconds(ACTIVATION_TTL_SECONDS);

            // Update only activation token & expiry; preserve all other user fields.
            user.setActivationToken(tokenHash);
            user.setActivationTokenExpiry(expiry);
            userRepository.saveAndFlush(user);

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

            emailService.sendEmail(user.getEmail(), subject, emailBody);

            log.info("Resent activation link for userId={} (role={})", user.getId(), user.getRole());
            return "A new activation link has been sent to the user's email.";
        } catch (RuntimeException | Error ex) {
            releaseReservation.run();
            throw ex;
        }
    }

    int getLastResendCacheSize() {
        return lastResendByUserId.size();
    }

    private boolean isInCooldown(Instant previous, Instant now) {
        return previous != null && Duration.between(previous, now).compareTo(RESEND_COOLDOWN) < 0;
    }

    private void pruneExpiredCooldowns(Instant now) {
        if (lastResendByUserId.size() <= PRUNE_THRESHOLD) {
            return;
        }
        lastResendByUserId.entrySet().removeIf(entry -> !isInCooldown(entry.getValue(), now));
    }

    private Instant reserveCooldown(Long userId, Instant now) {
        Instant[] previousHolder = new Instant[1];
        boolean[] acquired = new boolean[1];

        lastResendByUserId.compute(userId, (id, existing) -> {
            if (isInCooldown(existing, now)) {
                return existing;
            }
            previousHolder[0] = existing;
            acquired[0] = true;
            return now;
        });

        if (!acquired[0]) {
            throw new TooManyRequestsException(
                    "Please wait before resending another activation link."
            );
        }
        return previousHolder[0];
    }

    private void restoreCooldown(Long userId, Instant reserved, Instant previous) {
        lastResendByUserId.compute(userId, (id, current) ->
                Objects.equals(current, reserved) ? previous : current
        );
    }
}
