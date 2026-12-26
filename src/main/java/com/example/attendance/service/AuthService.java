package com.example.attendance.service;

import com.example.attendance.dto.LoginRequest;
import com.example.attendance.dto.RegisterRequest;
import com.example.attendance.entity.User;
import com.example.attendance.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Optional;

@Slf4j
@Service
public class AuthService {

    private static final String INVALID_CREDENTIALS_MESSAGE = "Invalid email or password";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final LoginRateLimiterService rateLimiter;
    private final String dummyHash;

    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService) {
        this(userRepository, passwordEncoder, jwtService, null);
    }

    @Autowired
    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            LoginRateLimiterService rateLimiter) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.rateLimiter = rateLimiter;
        this.dummyHash = passwordEncoder.encode("timing-protection-placeholder");
    }

    // Public self-registration is disabled.
    // Accounts must be created through the authorized admin workflow.
    public String register(RegisterRequest request) {
        throw new IllegalArgumentException(
                "Public registration is disabled. Contact your administrator."
        );
    }

    public String login(LoginRequest request) {
        return login(request, null);
    }

    public String login(LoginRequest request, String clientIp) {
        String email = request.getEmail() == null
                ? ""
                : request.getEmail().trim().toLowerCase(Locale.ROOT);
        String rawPassword = request.getPassword() == null ? "" : request.getPassword();

        if (rateLimiter != null) {
            rateLimiter.checkAllowed(clientIp, email);
        }

        Optional<User> optionalUser = userRepository.findByEmail(email)
                .or(() -> userRepository.findByEmailIgnoreCase(email));

        // Always perform password comparison and return the same generic error
        // for missing, wrong-password, or unactivated accounts to prevent enumeration.
        String hashToVerify = optionalUser
                .map(User::getPassword)
                .orElse(dummyHash);

        boolean passwordMatches = passwordEncoder.matches(rawPassword, hashToVerify);

        if (optionalUser.isEmpty() || !passwordMatches || !optionalUser.get().isEnabled()) {
            if (rateLimiter != null) {
                rateLimiter.recordFailure(clientIp, email);
            }
            log.warn("Rejected login attempt");
            throw new BadCredentialsException(INVALID_CREDENTIALS_MESSAGE);
        }

        User user = optionalUser.get();

        if (rateLimiter != null) {
            rateLimiter.recordSuccess(clientIp, email);
        }

        return jwtService.generateToken(
                user.getEmail(),
                user.getRole().name()
        );
    }
}
