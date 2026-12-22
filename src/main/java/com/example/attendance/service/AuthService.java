
package com.example.attendance.service;

import com.example.attendance.dto.RegisterRequest;
import com.example.attendance.dto.LoginRequest;
import com.example.attendance.entity.User;
import com.example.attendance.repository.UserRepository;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    // Public self-registration is disabled.
    // Accounts must be created through the authorized admin workflow.
    public String register(RegisterRequest request) {
        throw new IllegalArgumentException(
                "Public registration is disabled. Contact your administrator."
        );
    }

    public String login(LoginRequest request) {

        User user = userRepository.findByEmail(request.getEmail())
                .orElseThrow(() ->
                        new BadCredentialsException(
                                "Invalid email or password"
                        )
                );

        // Do not allow inactive accounts to log in.
        if (!user.isEnabled()) {
            throw new DisabledException(
                    "Your account is not activated. Please activate it first."
            );
        }

        if (!passwordEncoder.matches(
                request.getPassword(),
                user.getPassword())) {
            throw new BadCredentialsException(
                    "Invalid email or password"
            );
        }

        return jwtService.generateToken(
                user.getEmail(),
                user.getRole().name()
        );
    }
}
