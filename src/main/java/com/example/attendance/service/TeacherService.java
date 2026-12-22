
package com.example.attendance.service;

import com.example.attendance.dto.TeacherCreateRequest;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.User;
import com.example.attendance.exception.DuplicateResourceException;
import com.example.attendance.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Service
public class TeacherService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailOtpService emailOtpService;
    private final EmailService emailService;
    private final String frontendUrl;

    public TeacherService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            EmailOtpService emailOtpService,
            EmailService emailService,
            @Value("${app.frontend-url:http://localhost:5173}") String frontendUrl) {

        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.emailOtpService = emailOtpService;
        this.emailService = emailService;
        this.frontendUrl = frontendUrl;
    }

    @Transactional
    public String createTeacher(TeacherCreateRequest request) {

        String name = request.name().trim();
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        String department = request.department().trim();

        if (!emailOtpService.isEmailVerified(email)) {
            throw new IllegalArgumentException(
                    "Please verify the teacher's email using OTP first."
            );
        }

        if (userRepository.existsByEmail(email)) {
            throw new DuplicateResourceException(
                    "This email is already registered."
            );
        }

        String token = UUID.randomUUID().toString();
        Instant expiry = Instant.now().plusSeconds(24 * 60 * 60);

        User teacher = new User();
        teacher.setName(name);
        teacher.setEmail(email);
        teacher.setRole(Role.TEACHER);
        teacher.setEnabled(false);
        teacher.setActivationToken(token);
        teacher.setActivationTokenExpiry(expiry);

        // A random unknown password is stored until activation.
        teacher.setPassword(
                passwordEncoder.encode(UUID.randomUUID().toString())
        );

        userRepository.save(teacher);

        String activationLink =
                frontendUrl.replaceAll("/+$", "")
                        + "/activate-account?token=" + token;

        String emailBody =
                "Hello " + name + ",\n\n"
                        + "An account has been created for you in AttendEase.\n\n"
                        + "Open the following link to set your password:\n"
                        + activationLink + "\n\n"
                        + "This link expires in 24 hours and can be used only once.\n"
                        + "If you were not expecting this email, please contact your administrator.";

        emailService.sendEmail(
                email,
                "AttendEase - Activate Your Teacher Account",
                emailBody
        );

        emailOtpService.consumeEmailVerification(email);

        return "Teacher account created. An activation link has been sent to the teacher's email.";
    }
}
