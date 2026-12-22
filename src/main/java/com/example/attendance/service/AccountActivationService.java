
package com.example.attendance.service;

import com.example.attendance.dto.ActivateAccountRequest;
import com.example.attendance.entity.User;
import com.example.attendance.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
public class AccountActivationService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public AccountActivationService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public String activateAccount(ActivateAccountRequest request) {

        User user = userRepository
                .findByActivationToken(request.token())
                .orElseThrow(() -> new IllegalArgumentException(
                        "Invalid or already used activation link."
                ));

        if (user.getActivationTokenExpiry() == null
                || !Instant.now().isBefore(
                user.getActivationTokenExpiry())) {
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
}
