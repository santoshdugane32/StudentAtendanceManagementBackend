
package com.example.attendance.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Service
@RequiredArgsConstructor
public class EmailOtpService {

    private final EmailService emailService;

    private final SecureRandom secureRandom = new SecureRandom();

    private final ConcurrentMap<String, OtpData> otpStore =
            new ConcurrentHashMap<>();

    private final ConcurrentMap<String, Boolean> verifiedEmails =
            new ConcurrentHashMap<>();

    public void sendOtp(String email) {
        validateEmail(email);

        String key = normalizeEmail(email);

        // A new OTP requires email verification again.
        verifiedEmails.remove(key);

        String otp = String.format(
                "%06d",
                secureRandom.nextInt(1_000_000)
        );

        Instant expiry = Instant.now().plusSeconds(300);

        otpStore.put(key, new OtpData(otp, expiry, 0));

        try {
            emailService.sendEmail(
                    email.trim(),
                    "Student Attendance - Email Verification OTP",
                    "Your email verification OTP is: " + otp
                            + "\n\nThis OTP expires in 5 minutes."
                            + "\nDo not share this code with anyone."
            );
        } catch (RuntimeException exception) {
            otpStore.remove(key);
            throw exception;
        }
    }

    public boolean verifyOtp(String email, String submittedOtp) {
        if (email == null || email.isBlank()
                || submittedOtp == null || submittedOtp.isBlank()) {
            return false;
        }

        String key = normalizeEmail(email);
        OtpData data = otpStore.get(key);

        if (data == null) {
            return false;
        }

        if (!Instant.now().isBefore(data.expiry())
                || data.attempts() >= 5) {
            otpStore.remove(key, data);
            return false;
        }

        if (!data.otp().equals(submittedOtp.trim())) {
            OtpData updated = new OtpData(
                    data.otp(),
                    data.expiry(),
                    data.attempts() + 1
            );

            if (updated.attempts() >= 5) {
                otpStore.remove(key, data);
            } else {
                otpStore.replace(key, data, updated);
            }

            return false;
        }

        if (otpStore.remove(key, data)) {
            verifiedEmails.put(key, true);
            return true;
        }

        return false;
    }

    public boolean isEmailVerified(String email) {
        return email != null
                && !email.isBlank()
                && verifiedEmails.containsKey(normalizeEmail(email));
    }

    public void consumeEmailVerification(String email) {
        if (email != null && !email.isBlank()) {
            verifiedEmails.remove(normalizeEmail(email));
        }
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private void validateEmail(String email) {
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException(
                    "Email address is required");
        }
    }

    private record OtpData(
            String otp,
            Instant expiry,
            int attempts
    ) {}
}
