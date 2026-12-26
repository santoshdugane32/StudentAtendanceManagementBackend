package com.example.attendance.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class EmailService {

    private final JavaMailSender mailSender;

    public void sendEmail(String to, String subject, String body) {
        String correlationId = UUID.randomUUID().toString().substring(0, 8);
        String maskedRecipient = maskEmail(to);

        SimpleMailMessage message = new SimpleMailMessage();
        message.setTo(to);
        message.setSubject(subject);
        message.setText(body);

        try {
            mailSender.send(message);
            log.info("Email sent (ref={}, to={})", correlationId, maskedRecipient);
        } catch (MailException exception) {
            log.error(
                    "Email send failed (ref={}, to={}, error={})",
                    correlationId,
                    maskedRecipient,
                    exception.getClass().getSimpleName()
            );
            throw exception;
        }
    }

    static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "***";
        }
        String trimmed = email.trim();
        int atIndex = trimmed.indexOf('@');
        if (atIndex <= 0 || atIndex == trimmed.length() - 1) {
            return "***";
        }
        String local = trimmed.substring(0, atIndex);
        String domain = trimmed.substring(atIndex);
        String prefix = local.length() == 1 ? "*" : local.charAt(0) + "***";
        return prefix + domain;
    }
}
