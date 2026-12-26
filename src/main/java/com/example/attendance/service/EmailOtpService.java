package com.example.attendance.service;

import com.example.attendance.exception.TooManyRequestsException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Single-instance in-memory OTP verification service.
 *
 * Limitation: OTPs, verification flags, and resend rate limits live in memory,
 * so they reset on server restart and are not shared across multiple instances.
 * For multi-instance deployments, move this state to PostgreSQL or Redis.
 */
@Service
public class EmailOtpService {

    static final Duration OTP_TTL = Duration.ofMinutes(5);
    static final Duration VERIFIED_TTL = Duration.ofMinutes(15);
    static final Duration RESEND_COOLDOWN = Duration.ofSeconds(60);
    static final Duration RATE_LIMIT_WINDOW = Duration.ofHours(1);
    static final int MAX_SENDS_PER_WINDOW = 5;
    static final int MAX_VERIFY_ATTEMPTS = 5;

    private final EmailService emailService;
    private final Clock clock;

    private final SecureRandom secureRandom = new SecureRandom();

    private final ConcurrentMap<String, OtpData> otpStore = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Instant> verifiedEmails = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Deque<Instant>> sendHistory = new ConcurrentHashMap<>();

    @Autowired
    public EmailOtpService(EmailService emailService) {
        this(emailService, Clock.systemUTC());
    }

    public EmailOtpService(EmailService emailService, Clock clock) {
        this.emailService = emailService;
        this.clock = clock;
    }

    public void sendOtp(String email) {
        validateEmail(email);

        Instant now = clock.instant();
        purgeExpired(now);

        String key = normalizeEmail(email);
        enforceSendRateLimit(key, now);

        // A new OTP requires email verification again.
        verifiedEmails.remove(key);

        String otp = String.format(
                "%06d",
                secureRandom.nextInt(1_000_000)
        );

        Instant expiry = now.plus(OTP_TTL);
        otpStore.put(key, new OtpData(otp, expiry, 0));
        recordSend(key, now);

        try {
            emailService.sendEmail(
                    email.trim(),
                    "AttendEase - Email Verification OTP",
                    "Your email verification OTP is: " + otp
                            + "\n\nThis OTP expires in 5 minutes."
                            + "\nDo not share this code with anyone."
            );
        } catch (RuntimeException exception) {
            otpStore.remove(key);
            removeLastSend(key, now);
            throw exception;
        }
    }

    public boolean verifyOtp(String email, String submittedOtp) {
        if (email == null || email.isBlank()
                || submittedOtp == null || submittedOtp.isBlank()) {
            return false;
        }

        Instant now = clock.instant();
        purgeExpired(now);

        String key = normalizeEmail(email);
        OtpData data = otpStore.get(key);

        if (data == null) {
            return false;
        }

        if (!now.isBefore(data.expiry()) || data.attempts() >= MAX_VERIFY_ATTEMPTS) {
            otpStore.remove(key, data);
            return false;
        }

        if (!constantTimeEquals(data.otp(), submittedOtp.trim())) {
            OtpData updated = new OtpData(
                    data.otp(),
                    data.expiry(),
                    data.attempts() + 1
            );

            if (updated.attempts() >= MAX_VERIFY_ATTEMPTS) {
                otpStore.remove(key, data);
            } else {
                otpStore.replace(key, data, updated);
            }

            return false;
        }

        if (otpStore.remove(key, data)) {
            verifiedEmails.put(key, now.plus(VERIFIED_TTL));
            return true;
        }

        return false;
    }

    public boolean isEmailVerified(String email) {
        if (email == null || email.isBlank()) {
            return false;
        }

        Instant now = clock.instant();
        String key = normalizeEmail(email);
        Instant expiry = verifiedEmails.get(key);

        if (expiry == null) {
            return false;
        }

        if (!now.isBefore(expiry)) {
            verifiedEmails.remove(key, expiry);
            return false;
        }

        return true;
    }

    public void consumeEmailVerification(String email) {
        if (email != null && !email.isBlank()) {
            verifiedEmails.remove(normalizeEmail(email));
        }
    }

    int getOtpStoreSize() {
        return otpStore.size();
    }

    int getVerifiedStoreSize() {
        return verifiedEmails.size();
    }

    private void enforceSendRateLimit(String key, Instant now) {
        Deque<Instant> history = sendHistory.get(key);
        if (history == null) {
            return;
        }

        synchronized (history) {
            Instant windowStart = now.minus(RATE_LIMIT_WINDOW);
            while (!history.isEmpty() && history.peekFirst().isBefore(windowStart)) {
                history.pollFirst();
            }

            if (!history.isEmpty()) {
                Instant lastSent = history.peekLast();
                if (lastSent != null && Duration.between(lastSent, now).compareTo(RESEND_COOLDOWN) < 0) {
                    throw new TooManyRequestsException(
                            "Please wait before requesting another OTP."
                    );
                }
            }

            if (history.size() >= MAX_SENDS_PER_WINDOW) {
                throw new TooManyRequestsException(
                        "Too many OTP requests. Please try again later."
                );
            }
        }
    }

    private void recordSend(String key, Instant now) {
        Deque<Instant> history = sendHistory.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (history) {
            history.addLast(now);
        }
    }

    private void removeLastSend(String key, Instant now) {
        Deque<Instant> history = sendHistory.get(key);
        if (history == null) {
            return;
        }
        synchronized (history) {
            if (!history.isEmpty() && now.equals(history.peekLast())) {
                history.pollLast();
            }
            if (history.isEmpty()) {
                sendHistory.remove(key, history);
            }
        }
    }

    private void purgeExpired(Instant now) {
        otpStore.entrySet().removeIf(entry -> !now.isBefore(entry.getValue().expiry()));
        verifiedEmails.entrySet().removeIf(entry -> !now.isBefore(entry.getValue()));

        Instant windowStart = now.minus(RATE_LIMIT_WINDOW);
        sendHistory.entrySet().removeIf(entry -> {
            Deque<Instant> history = entry.getValue();
            synchronized (history) {
                while (!history.isEmpty() && history.peekFirst().isBefore(windowStart)) {
                    history.pollFirst();
                }
                return history.isEmpty();
            }
        });
    }

    private boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8)
        );
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private void validateEmail(String email) {
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException("Email address is required");
        }
    }

    private record OtpData(
            String otp,
            Instant expiry,
            int attempts
    ) {}
}
