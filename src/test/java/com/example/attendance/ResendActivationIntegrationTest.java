package com.example.attendance;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.User;
import com.example.attendance.repository.UserRepository;
import com.example.attendance.service.AccountActivationService;
import com.example.attendance.service.FaceRecognitionClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ResendActivationIntegrationTest {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("/activate-account\\?token=([^\\s]+)");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private JavaMailSender javaMailSender;

    @MockitoBean
    private FaceRecognitionClient faceRecognitionClient;

    private User adminUser;
    private User activeTeacher;
    private User activeStudent;
    private User pendingTeacher;
    private User pendingStudent;
    private User disabledAdmin;
    private String adminToken;
    private String teacherToken;
    private String studentToken;

    @BeforeEach
    void setUp() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            String url = conn.getMetaData().getURL();
            assertTrue(url.startsWith("jdbc:h2:mem:"), "Refusing to run against non-H2 DB: " + url);
        }
        userRepository.deleteAll();

        adminUser = saveUser("Admin", "admin.rec@test.local", "AdminPass123!", Role.ADMIN, true, null, null);
        activeTeacher = saveUser("Active Teacher", "t.active.rec@test.local", "TeachPass123!", Role.TEACHER, true, null, null);
        activeStudent = saveUser("Active Student", "s.active.rec@test.local", "StudPass123!", Role.STUDENT, true, null, null);
        pendingTeacher = saveUser("Pending Teacher", "t.pending.rec@test.local", "Placeholder1!", Role.TEACHER, false,
                "legacy-plaintext-teacher-token", Instant.now().plusSeconds(120));
        pendingStudent = saveUser("Pending Student", "s.pending.rec@test.local", "Placeholder2!", Role.STUDENT, false,
                "legacy-plaintext-student-token", Instant.now().minusSeconds(120));
        disabledAdmin = saveUser("Disabled Admin", "admin.disabled.rec@test.local", "Placeholder3!", Role.ADMIN, false,
                "legacy-admin-token", Instant.now().plusSeconds(120));

        adminToken = login("admin.rec@test.local", "AdminPass123!");
        teacherToken = login("t.active.rec@test.local", "TeachPass123!");
        studentToken = login("s.active.rec@test.local", "StudPass123!");
    }

    @AfterEach
    void tearDown() {
        userRepository.deleteAll();
    }

    @Test
    void enforcesAdminOnlyAuthAndRejectsMissingActiveAndAdminTargets() throws Exception {
        // Unauthenticated -> 401
        mockMvc.perform(post("/api/auth/users/" + pendingTeacher.getId() + "/resend-activation"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));

        // TEACHER & STUDENT -> 403
        mockMvc.perform(post("/api/auth/users/" + pendingTeacher.getId() + "/resend-activation")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(post("/api/auth/users/" + pendingStudent.getId() + "/resend-activation")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // Invalid ID -> 400
        mockMvc.perform(post("/api/auth/users/0/resend-activation")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());

        // Missing user -> 404
        mockMvc.perform(post("/api/auth/users/999999/resend-activation")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));

        // Already-active TEACHER & STUDENT -> 400
        mockMvc.perform(post("/api/auth/users/" + activeTeacher.getId() + "/resend-activation")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/auth/users/" + activeStudent.getId() + "/resend-activation")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());

        // Disabled ADMIN -> 400
        mockMvc.perform(post("/api/auth/users/" + disabledAdmin.getId() + "/resend-activation")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(javaMailSender);
        assertEquals("legacy-plaintext-teacher-token",
                userRepository.findById(pendingTeacher.getId()).orElseThrow().getActivationToken());
    }

    @Test
    void recoversLegacyTeacherAndStudentTokensHashesAtRestRefreshesExpiryAndNeverLeaksToken() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(AccountActivationService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        String originalPwHash = pendingTeacher.getPassword();
        Instant before = Instant.now();

        try {
            MvcResult res = mockMvc.perform(post("/api/auth/users/" + pendingTeacher.getId() + "/resend-activation")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.message").exists())
                    .andReturn();

            ArgumentCaptor<SimpleMailMessage> mailCaptor = ArgumentCaptor.forClass(SimpleMailMessage.class);
            verify(javaMailSender, times(1)).send(mailCaptor.capture());
            String emailedBody = mailCaptor.getValue().getText();
            String rawToken = extractToken(emailedBody);
            assertNotNull(rawToken);
            assertNotEquals("legacy-plaintext-teacher-token", rawToken);

            User updated = userRepository.findById(pendingTeacher.getId()).orElseThrow();
            String storedHash = updated.getActivationToken();
            assertNotNull(storedHash);
            assertEquals(64, storedHash.length());
            assertTrue(storedHash.matches("^[0-9a-f]{64}$"));
            assertNotEquals(rawToken, storedHash);
            assertEquals(AccountActivationService.hashToken(rawToken), storedHash);

            // Unrelated fields preserved; expiry refreshed to ~24 hours.
            assertEquals("Pending Teacher", updated.getName());
            assertEquals("t.pending.rec@test.local", updated.getEmail());
            assertEquals(Role.TEACHER, updated.getRole());
            assertFalse(updated.isEnabled());
            assertEquals(originalPwHash, updated.getPassword());
            assertTrue(updated.getActivationTokenExpiry().isAfter(before.plusSeconds(23 * 3600 + 3000)));
            assertTrue(updated.getActivationTokenExpiry().isBefore(Instant.now().plusSeconds(24 * 3600 + 60)));

            // Neither HTTP response nor logs expose raw token, digest, or email.
            String respBody = res.getResponse().getContentAsString();
            assertFalse(respBody.contains(rawToken));
            assertFalse(respBody.contains(storedHash));
            for (ILoggingEvent event : appender.list) {
                String msg = event.getFormattedMessage();
                assertFalse(msg.contains(rawToken));
                assertFalse(msg.contains(storedHash));
                assertFalse(msg.contains("t.pending.rec@test.local"));
            }

            // Immediate resend blocked by 60s cooldown.
            mockMvc.perform(post("/api/auth/users/" + pendingTeacher.getId() + "/resend-activation")
                            .header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("RATE_LIMITED"));

            // Old legacy plaintext token cannot activate.
            mockMvc.perform(post("/api/auth/activate")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"token\":\"legacy-plaintext-teacher-token\",\"password\":\"RecoveredPass123!\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_ACTIVATION_TOKEN"));

            // New emailed raw token activates cleanly and enables login.
            mockMvc.perform(post("/api/auth/activate")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"token\":\"" + rawToken + "\",\"password\":\"RecoveredPass123!\"}"))
                    .andExpect(status().isOk());

            User activated = userRepository.findById(pendingTeacher.getId()).orElseThrow();
            assertTrue(activated.isEnabled());
            assertNull(activated.getActivationToken());
            assertNull(activated.getActivationTokenExpiry());
            assertNotNull(login("t.pending.rec@test.local", "RecoveredPass123!"));

            // Reusing the token fails.
            mockMvc.perform(post("/api/auth/activate")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"token\":\"" + rawToken + "\",\"password\":\"AnotherPass123!\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_ACTIVATION_TOKEN"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void rollsBackTokenUpdateAndCooldownWhenEmailDeliveryFails() throws Exception {
        String originalToken = pendingStudent.getActivationToken();
        Instant originalExpiry = pendingStudent.getActivationTokenExpiry();

        doThrow(new MailSendException("smtp down")).when(javaMailSender).send(any(SimpleMailMessage.class));

        mockMvc.perform(post("/api/auth/users/" + pendingStudent.getId() + "/resend-activation")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("EMAIL_SERVICE_UNAVAILABLE"));

        // Transaction rolled back: original token & expiry remain intact (no ambiguous state).
        User afterFail = userRepository.findById(pendingStudent.getId()).orElseThrow();
        assertEquals(originalToken, afterFail.getActivationToken());
        assertEquals(originalExpiry.getEpochSecond(), afterFail.getActivationTokenExpiry().getEpochSecond());
        assertFalse(afterFail.isEnabled());

        // Cooldown was also rolled back, so retry succeeds immediately once email recovers.
        doNothing().when(javaMailSender).send(any(SimpleMailMessage.class));
        mockMvc.perform(post("/api/auth/users/" + pendingStudent.getId() + "/resend-activation")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        User afterRetry = userRepository.findById(pendingStudent.getId()).orElseThrow();
        assertTrue(afterRetry.getActivationToken().matches("^[0-9a-f]{64}$"));
        assertNotEquals(originalToken, afterRetry.getActivationToken());
    }

    private User saveUser(String name, String email, String rawPw, Role role, boolean enabled, String token, Instant expiry) {
        User u = new User();
        u.setName(name);
        u.setEmail(email);
        u.setPassword(passwordEncoder.encode(rawPw));
        u.setRole(role);
        u.setEnabled(enabled);
        u.setActivationToken(token);
        u.setActivationTokenExpiry(expiry);
        return userRepository.saveAndFlush(u);
    }

    private String login(String email, String pw) throws Exception {
        return mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + pw + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString().trim();
    }

    private String extractToken(String body) {
        List<String> matches = TOKEN_PATTERN.matcher(body).results()
                .map(m -> m.group(1))
                .toList();
        assertEquals(1, matches.size(), "Expected exactly one activation token in email body");
        return matches.get(0);
    }
}
