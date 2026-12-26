package com.example.attendance.service;

import com.example.attendance.controller.StudentController;
import com.example.attendance.dto.StudentUpdateRequest;
import com.example.attendance.entity.Student;
import com.example.attendance.exception.DuplicateResourceException;
import com.example.attendance.exception.GlobalExceptionHandler;
import com.example.attendance.exception.TooManyRequestsException;
import com.example.attendance.repository.StudentRepository;
import com.example.attendance.repository.UserRepository;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.MailSendException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class Batch2HardeningTest {

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void emailOtpServiceEnforcesExpirySingleUseAttemptsCooldownAndHourlyLimit() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-26T10:00:00Z"));
        EmailService emailService = mock(EmailService.class);
        AtomicReference<String> lastOtp = new AtomicReference<>();

        doAnswer(inv -> {
            String body = inv.getArgument(2);
            Matcher m = Pattern.compile("(\\d{6})").matcher(body);
            assertTrue(m.find());
            lastOtp.set(m.group(1));
            return null;
        }).when(emailService).sendEmail(anyString(), anyString(), anyString());

        EmailOtpService otpService = new EmailOtpService(emailService, clock);

        // Missing, blank, null, and mismatched-length OTPs fail safely without verifying.
        assertFalse(otpService.verifyOtp("unknown@example.com", "123456"));
        assertFalse(otpService.verifyOtp("student@example.com", null));
        assertFalse(otpService.verifyOtp("student@example.com", "   "));
        assertFalse(otpService.verifyOtp("student@example.com", "12345"));

        // Send #1 succeeds.
        otpService.sendOtp("student@example.com");
        String otp1 = lastOtp.get();

        // Immediate resend blocked by 60s cooldown.
        assertThrows(TooManyRequestsException.class, () -> otpService.sendOtp("student@example.com"));

        // Verify succeeds once (with whitespace trimmed), then single-use blocks second attempt.
        assertTrue(otpService.verifyOtp("student@example.com", "  " + otp1 + "  "));
        assertFalse(otpService.verifyOtp("student@example.com", otp1));
        assertTrue(otpService.isEmailVerified("student@example.com"));

        // Verification flag expires after 15 minutes.
        clock.advance(Duration.ofMinutes(16));
        assertFalse(otpService.isEmailVerified("student@example.com"));

        // Send #2 expires after 5 minutes.
        otpService.sendOtp("student@example.com");
        String otp2 = lastOtp.get();
        clock.advance(Duration.ofMinutes(6));
        assertFalse(otpService.verifyOtp("student@example.com", otp2));
        assertEquals(0, otpService.getOtpStoreSize());

        // Send #3 fails after 5 wrong attempts.
        otpService.sendOtp("student@example.com");
        String otp3 = lastOtp.get();
        for (int i = 0; i < 5; i++) {
            assertFalse(otpService.verifyOtp("student@example.com", "000000"));
        }
        assertFalse(otpService.verifyOtp("student@example.com", otp3));

        // Hourly cap (max 5 sends per hour): sends #4 and #5 succeed after cooldown, #6 blocked.
        clock.advance(Duration.ofSeconds(61));
        otpService.sendOtp("student@example.com");
        clock.advance(Duration.ofSeconds(61));
        otpService.sendOtp("student@example.com");
        clock.advance(Duration.ofSeconds(61));
        assertThrows(TooManyRequestsException.class, () -> otpService.sendOtp("student@example.com"));

        // Failed email send rolls back fail@example.com OTP and rate-limit record
        // without disturbing student@example.com's still-valid OTP.
        int storeSizeBeforeFail = otpService.getOtpStoreSize();
        doThrow(new MailSendException("smtp down"))
                .when(emailService).sendEmail(eq("fail@example.com"), anyString(), anyString());
        assertThrows(MailSendException.class, () -> otpService.sendOtp("fail@example.com"));
        assertEquals(storeSizeBeforeFail, otpService.getOtpStoreSize());
        doNothing().when(emailService).sendEmail(eq("fail@example.com"), anyString(), anyString());
        assertDoesNotThrow(() -> otpService.sendOtp("fail@example.com"));
    }

    @Test
    void studentUpdateDtoValidationAndProtectedFieldsAndAuthorization() {
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

        StudentUpdateRequest invalid = new StudentUpdateRequest("", "bad-email", null, null, null, true);
        Set<ConstraintViolation<StudentUpdateRequest>> violations = validator.validate(invalid);
        assertTrue(violations.size() >= 2);

        StudentRepository studentRepo = mock(StudentRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        EmailService emailService = mock(EmailService.class);

        StudentService service = new StudentService(
                studentRepo, userRepo, encoder, emailService, "http://localhost:5173");

        Student existing = new Student();
        existing.setId(42L);
        existing.setRollNumber("CS-042");
        existing.setFullName("Original Name");
        existing.setEmail("orig@example.com");
        existing.setEmailVerified(true);
        existing.setActive(true);

        when(studentRepo.findById(42L)).thenReturn(Optional.of(existing));
        when(studentRepo.save(any(Student.class))).thenAnswer(inv -> inv.getArgument(0));

        // Valid update preserves protected id, rollNumber, and emailVerified.
        StudentUpdateRequest valid = new StudentUpdateRequest(
                "  New Name  ", "  ORIG@example.com  ", "ECE", "3", "B", false);
        Student updated = service.updateStudent(42L, valid);
        assertEquals(42L, updated.getId());
        assertEquals("CS-042", updated.getRollNumber());
        assertTrue(updated.isEmailVerified());
        assertEquals("New Name", updated.getFullName());
        assertEquals("orig@example.com", updated.getEmail());
        assertEquals("ECE", updated.getDepartment());
        assertFalse(updated.isActive());

        // Duplicate email belonging to user account rejected with 409.
        when(studentRepo.findByEmailIgnoreCase("other@example.com")).thenReturn(Optional.empty());
        when(userRepo.existsByEmail("other@example.com")).thenReturn(true);
        assertThrows(
                DuplicateResourceException.class,
                () -> service.updateStudent(
                        42L, new StudentUpdateRequest("Name", "other@example.com", "CS", "2", "A", true))
        );

        // Role check: only ADMIN can call StudentController.updateStudent.
        try (AnnotationConfigApplicationContext ctx =
                     new AnnotationConfigApplicationContext(StudentUpdateSecurityConfig.class)) {
            StudentController controller = ctx.getBean(StudentController.class);
            setRole("ROLE_STUDENT");
            assertThrows(AccessDeniedException.class, () -> controller.updateStudent(42L, valid));
            setRole("ROLE_TEACHER");
            assertThrows(AccessDeniedException.class, () -> controller.updateStudent(42L, valid));
        }
    }

    @Test
    void rateLimitExceptionMapsTo429Json() throws Exception {
        MockMvc mockMvc = MockMvcBuilders
                .standaloneSetup(new RateLimitedTestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mockMvc.perform(get("/test/rate-limit"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    void prodProfileDisablesSwaggerAndSqlLogging() {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-prod.yaml"));
        Properties props = yaml.getObject();
        assertNotNull(props);
        assertEquals("false", props.getProperty("springdoc.swagger-ui.enabled"));
        assertEquals("false", props.getProperty("springdoc.api-docs.enabled"));
        assertEquals("false", props.getProperty("spring.jpa.show-sql"));
    }

    @Test
    void emailServiceMasksRecipientsSafely() {
        assertEquals("s***@example.com", EmailService.maskEmail("student@example.com"));
        assertEquals("*@example.com", EmailService.maskEmail("a@example.com"));
        assertEquals("***", EmailService.maskEmail(null));
        assertEquals("***", EmailService.maskEmail("not-an-email"));
    }

    private void setRole(String authority) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        "user@example.com",
                        null,
                        List.of(new SimpleGrantedAuthority(authority))
                )
        );
    }

    @RestController
    static class RateLimitedTestController {
        @GetMapping("/test/rate-limit")
        String rateLimited() {
            throw new TooManyRequestsException("Please wait before requesting another OTP.");
        }
    }

    @Configuration
    @EnableMethodSecurity
    static class StudentUpdateSecurityConfig {
        @Bean
        StudentService studentService() {
            return mock(StudentService.class);
        }

        @Bean
        EmailOtpService emailOtpService() {
            return mock(EmailOtpService.class);
        }

        @Bean
        FaceRecognitionClient faceRecognitionClient() {
            return mock(FaceRecognitionClient.class);
        }

        @Bean
        TeacherScopeService teacherScopeService() {
            return mock(TeacherScopeService.class);
        }

        @Bean
        StudentController studentController(
                StudentService studentService,
                EmailOtpService emailOtpService,
                FaceRecognitionClient faceRecognitionClient,
                TeacherScopeService teacherScopeService) {
            return new StudentController(studentService, emailOtpService, faceRecognitionClient, teacherScopeService);
        }
    }

    static class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant initial) {
            this.current = initial;
        }

        void advance(Duration duration) {
            this.current = this.current.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
