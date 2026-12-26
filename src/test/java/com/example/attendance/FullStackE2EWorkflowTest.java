package com.example.attendance;

import com.example.attendance.entity.Role;
import com.example.attendance.entity.User;
import com.example.attendance.repository.UserRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "E2E_TEST_ENABLED", matches = "true")
class FullStackE2EWorkflowTest {

    private static final String EXPECTED_TEST_DB = "attendease_pgvector_test";
    private static final String E2E_SERVICE_KEY = "e2e-test-service-key";
    private static final String FASTAPI_URL = "http://127.0.0.1:18000";

    @DynamicPropertySource
    static void registerE2eProperties(DynamicPropertyRegistry registry) {
        String host = System.getenv().getOrDefault("PG_TEST_HOST", PostgresIntegrationTest.EXPECTED_TEST_HOST);
        String port = System.getenv().getOrDefault("PG_TEST_PORT", String.valueOf(PostgresIntegrationTest.EXPECTED_TEST_PORT));
        String db = System.getenv().getOrDefault("PG_TEST_DB", EXPECTED_TEST_DB);
        String user = System.getenv().getOrDefault("PG_TEST_USER", "attendease_test");
        String password = System.getenv().getOrDefault("PG_TEST_PASSWORD", "");

        int validatedPort = PostgresIntegrationTest.validateTestTarget(host, port, db);

        registry.add("spring.datasource.url", () -> "jdbc:postgresql://" + PostgresIntegrationTest.EXPECTED_TEST_HOST + ":" + validatedPort + "/" + EXPECTED_TEST_DB);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.datasource.username", () -> user);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "update");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("face.recognition.url", () -> FASTAPI_URL);
        registry.add("face.recognition.api-key", () -> System.getenv().getOrDefault("E2E_SERVICE_API_KEY", E2E_SERVICE_KEY));
    }

    @LocalServerPort
    private int serverPort;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private JavaMailSender javaMailSender;

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<SimpleMailMessage> capturedEmails = new CopyOnWriteArrayList<>();

    private String baseUrl() {
        return "http://127.0.0.1:" + serverPort;
    }

    @BeforeAll
    void verifyIsolatedTargetAndSeedAdmin() {
        String dbName = jdbcTemplate.queryForObject("SELECT current_database()", String.class);
        Integer port = jdbcTemplate.queryForObject("SELECT inet_server_port()", Integer.class);
        assertEquals(EXPECTED_TEST_DB, dbName);
        assertNotEquals("attendance_db", dbName);
        assertNotNull(port);
        assertEquals(PostgresIntegrationTest.EXPECTED_TEST_PORT, port);
        assertNotEquals(5432, port);

        // Clean only the isolated test database tables.
        jdbcTemplate.execute("TRUNCATE TABLE student_faces, attendance, students, users RESTART IDENTITY CASCADE");

        User admin = new User();
        admin.setName("E2E Admin");
        admin.setEmail("admin@e2e.local");
        admin.setPassword(passwordEncoder.encode("AdminE2ePass123!"));
        admin.setRole(Role.ADMIN);
        admin.setEnabled(true);
        userRepository.saveAndFlush(admin);

        // Capture outgoing emails cleanly in memory (never send real SMTP).
        doAnswer(invocation -> {
            SimpleMailMessage msg = invocation.getArgument(0);
            capturedEmails.add(msg);
            return null;
        }).when(javaMailSender).send(any(SimpleMailMessage.class));
    }

    @Test
    void allTenAttendEaseWorkflowsPassEndToEndAcrossSpringBootFastApiAndPgVector() throws Exception {
        String today = LocalDate.now(ZoneId.of("Asia/Kolkata")).toString();

        // Confirm FastAPI health over real HTTP before testing.
        HttpResponse<String> health = http.send(
                HttpRequest.newBuilder(URI.create(FASTAPI_URL + "/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, health.statusCode(), "FastAPI /health must be UP");
        assertEquals("UP", mapper.readTree(health.body()).get("pgvector").asString());

        // Workflow 9a: Unauthenticated backend request & unauthenticated FastAPI call rejected.
        HttpResponse<String> unauth = get("/api/students", null);
        assertEquals(401, unauth.statusCode());
        assertEquals("SESSION_EXPIRED", mapper.readTree(unauth.body()).get("code").asString());

        HttpResponse<String> directFastApi = http.send(
                multipartRequest(FASTAPI_URL + "/recognize-face", solidJpeg(255, 0, 0), "a.jpg", null),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(401, directFastApi.statusCode(), "FastAPI must reject missing X-Service-Key");

        // Workflow 1: Admin login + dashboard data access.
        String adminToken = login("admin@e2e.local", "AdminE2ePass123!");
        assertFalse(adminToken.isBlank());
        assertEquals(200, get("/api/settings", adminToken).statusCode());

        // Workflow 2: Admin creates teacher via OTP, receives activation link, activates, logs in.
        String teacherEmail = "teacher@e2e.local";
        sendOtp(adminToken, teacherEmail);
        String teacherOtp = extractOtp(lastEmailTo(teacherEmail));
        // Workflow 10a: Invalid OTP rejected.
        assertEquals(400, verifyOtp(adminToken, teacherEmail, "000000").statusCode());
        assertEquals(200, verifyOtp(adminToken, teacherEmail, teacherOtp).statusCode());

        HttpResponse<String> createTeacher = postJson(
                "/api/teachers",
                "{\"name\":\"E2E Teacher\",\"email\":\"" + teacherEmail + "\",\"department\":\"CS\",\"assignments\":[{\"department\":\"CS\",\"year\":\"3\",\"section\":\"A\"}]}",
                adminToken
        );
        assertEquals(201, createTeacher.statusCode());
        String activationToken = extractActivationToken(lastEmailTo(teacherEmail));
        assertNotNull(activationToken);

        HttpResponse<String> activate = postJson(
                "/api/auth/activate",
                "{\"token\":\"" + activationToken + "\",\"password\":\"TeacherE2e123!\"}",
                null
        );
        assertEquals(200, activate.statusCode());

        String teacherToken = login(teacherEmail, "TeacherE2e123!");
        assertFalse(teacherToken.isBlank());
        assertEquals(403, get("/api/settings", teacherToken).statusCode());

        // Workflow 10b: Reused activation token & expired activation token rejected cleanly.
        HttpResponse<String> reuse = postJson(
                "/api/auth/activate",
                "{\"token\":\"" + activationToken + "\",\"password\":\"OtherPass123!\"}",
                null
        );
        assertEquals(400, reuse.statusCode());
        assertEquals("INVALID_ACTIVATION_TOKEN", mapper.readTree(reuse.body()).get("code").asString());

        User expired = new User();
        expired.setName("Expired Teacher");
        expired.setEmail("expired@e2e.local");
        expired.setPassword(passwordEncoder.encode("placeholder"));
        expired.setRole(Role.TEACHER);
        expired.setEnabled(false);
        expired.setActivationToken(com.example.attendance.service.AccountActivationService.hashToken("expired-e2e-token"));
        expired.setActivationTokenExpiry(Instant.now().minusSeconds(60));
        userRepository.saveAndFlush(expired);

        HttpResponse<String> expiredResp = postJson(
                "/api/auth/activate",
                "{\"token\":\"expired-e2e-token\",\"password\":\"FreshPass123!\"}",
                null
        );
        assertEquals(400, expiredResp.statusCode());
        assertEquals("INVALID_ACTIVATION_TOKEN", mapper.readTree(expiredResp.body()).get("code").asString());

        // Workflow 3: Student registration validation & OTP verification.
        HttpResponse<String> badStudent = postJson(
                "/api/students",
                "{\"rollNumber\":\"\",\"fullName\":\"\",\"email\":\"bad-email\"}",
                adminToken
        );
        assertEquals(400, badStudent.statusCode());
        assertEquals("VALIDATION_ERROR", mapper.readTree(badStudent.body()).get("code").asString());

        HttpResponse<String> unverifiedStudent = postJson(
                "/api/students",
                "{\"rollNumber\":\"E2E-001\",\"fullName\":\"Alice E2E\",\"email\":\"alice@e2e.local\",\"department\":\"CS\",\"year\":\"3\",\"section\":\"A\",\"active\":true}",
                adminToken
        );
        assertEquals(400, unverifiedStudent.statusCode());

        sendOtp(adminToken, "alice@e2e.local");
        assertEquals(200, verifyOtp(adminToken, "alice@e2e.local", extractOtp(lastEmailTo("alice@e2e.local"))).statusCode());
        HttpResponse<String> s1Resp = postJson(
                "/api/students",
                "{\"rollNumber\":\"E2E-001\",\"fullName\":\"Alice E2E\",\"email\":\"alice@e2e.local\",\"department\":\"CS\",\"year\":\"3\",\"section\":\"A\",\"active\":true}",
                adminToken
        );
        assertEquals(201, s1Resp.statusCode());
        long student1Id = mapper.readTree(s1Resp.body()).get("id").asLong();

        // Register second (active) student for duplicate-face test + third (inactive) student.
        sendOtp(adminToken, "bob@e2e.local");
        assertEquals(200, verifyOtp(adminToken, "bob@e2e.local", extractOtp(lastEmailTo("bob@e2e.local"))).statusCode());
        HttpResponse<String> s2Resp = postJson(
                "/api/students",
                "{\"rollNumber\":\"E2E-002\",\"fullName\":\"Bob E2E\",\"email\":\"bob@e2e.local\",\"department\":\"CS\",\"year\":\"3\",\"section\":\"A\",\"active\":true}",
                adminToken
        );
        assertEquals(201, s2Resp.statusCode());
        long student2Id = mapper.readTree(s2Resp.body()).get("id").asLong();

        sendOtp(adminToken, "inactive@e2e.local");
        assertEquals(200, verifyOtp(adminToken, "inactive@e2e.local", extractOtp(lastEmailTo("inactive@e2e.local"))).statusCode());
        HttpResponse<String> s3Resp = postJson(
                "/api/students",
                "{\"rollNumber\":\"E2E-003\",\"fullName\":\"Inactive E2E\",\"email\":\"inactive@e2e.local\",\"department\":\"ECE\",\"year\":\"2\",\"section\":\"B\",\"active\":false}",
                adminToken
        );
        assertEquals(201, s3Resp.statusCode());
        long inactiveId = mapper.readTree(s3Resp.body()).get("id").asLong();

        // Workflow 4: Face registration + duplicate-face rejection across real Spring Boot -> FastAPI -> pgvector.
        byte[] faceA = solidJpeg(255, 0, 0);      // basis e_0
        byte[] faceAAlt = solidJpeg(255, 160, 0);  // cos 0.58 with e_0 (>= 0.55 duplicate)
        byte[] faceB = solidJpeg(0, 0, 255);      // orthogonal e_2 (unrecognized)

        HttpResponse<String> reg1 = postMultipart(
                "/api/students/" + student1Id + "/face", faceA, "faceA.jpg", adminToken
        );
        assertEquals(200, reg1.statusCode(), "Face registration failed: " + reg1.body());
        assertEquals(512, mapper.readTree(reg1.body()).get("embedding_dimensions").asInt());

        HttpResponse<String> dupFace = postMultipart(
                "/api/students/" + student2Id + "/face", faceAAlt, "faceA_alt.jpg", adminToken
        );
        assertEquals(409, dupFace.statusCode(), "Expected duplicate face 409: " + dupFace.body());
        assertTrue(dupFace.body().contains("This face is already registered"));
        assertFalse(dupFace.body().contains("Alice E2E"));
        assertEquals(1, count("student_faces"), "Duplicate registration must not insert extra row");

        // Workflow 5: Face recognition (unrecognized rejected, matching recorded as PRESENT).
        HttpResponse<String> unknown = postMultipart("/api/attendance/face", faceB, "faceB.jpg", teacherToken);
        assertEquals(400, unknown.statusCode());

        HttpResponse<String> markOk = postMultipart("/api/attendance/face", faceA, "faceA.jpg", teacherToken);
        assertEquals(201, markOk.statusCode(), "Face attendance failed: " + markOk.body());
        assertEquals(student1Id, mapper.readTree(markOk.body()).get("studentId").asLong());
        assertEquals("PRESENT", mapper.readTree(markOk.body()).get("status").asString());
        assertEquals(1, count("attendance"));

        // Workflow 6: Repeated attendance for same student/date rejected with 409.
        HttpResponse<String> dupAtt = postMultipart("/api/attendance/face", faceA, "faceA.jpg", teacherToken);
        assertEquals(409, dupAtt.statusCode());
        assertTrue(dupAtt.body().contains("Attendance already exists"));
        assertEquals(1, count("attendance"));

        // Workflow 7: Out-of-scope teacher denied (403); admin rejected on inactive student (400).
        HttpResponse<String> outOfScopeAtt = postJson(
                "/api/attendance",
                "{\"studentId\":" + inactiveId + ",\"date\":\"" + today + "\",\"status\":\"PRESENT\"}",
                teacherToken
        );
        assertEquals(403, outOfScopeAtt.statusCode());
        HttpResponse<String> inactiveAtt = postJson(
                "/api/attendance",
                "{\"studentId\":" + inactiveId + ",\"date\":\"" + today + "\",\"status\":\"PRESENT\"}",
                adminToken
        );
        assertEquals(400, inactiveAtt.statusCode());
        assertEquals(1, count("attendance"));

        // Workflow 8: Attendance report queries & date filtering.
        HttpResponse<String> allAtt = get("/api/attendance", teacherToken);
        assertEquals(200, allAtt.statusCode());
        assertEquals(1, mapper.readTree(allAtt.body()).size());

        HttpResponse<String> byDate = get("/api/attendance/date/" + today, teacherToken);
        assertEquals(200, byDate.statusCode());
        assertEquals(1, mapper.readTree(byDate.body()).size());

        HttpResponse<String> summary = get("/api/attendance/summary/today", teacherToken);
        assertEquals(200, summary.statusCode());
        assertEquals(1, mapper.readTree(summary.body()).get("present").asInt());

        // Workflow 9b: Student role isolation & unauthorized requests make zero mutations.
        // Student registration auto-creates the STUDENT User row; set a known test password on it.
        User studentUser = userRepository.findByEmail("alice@e2e.local")
                .orElseThrow(() -> new AssertionError("Expected auto-created STUDENT user for alice@e2e.local"));
        assertEquals(Role.STUDENT, studentUser.getRole());
        studentUser.setPassword(passwordEncoder.encode("StudentE2e123!"));
        studentUser.setEnabled(true);
        userRepository.saveAndFlush(studentUser);
        String studentToken = login("alice@e2e.local", "StudentE2e123!");

        assertEquals(200, get("/api/attendance/student/" + student1Id, studentToken).statusCode());
        assertEquals(403, get("/api/attendance/student/" + student2Id, studentToken).statusCode());
        assertEquals(403, get("/api/settings", studentToken).statusCode());
        assertEquals(403, postJson(
                "/api/attendance",
                "{\"studentId\":" + student2Id + ",\"date\":\"" + today + "\",\"status\":\"PRESENT\"}",
                studentToken
        ).statusCode());
        assertEquals(403, postMultipart("/api/students/" + student2Id + "/face", faceB, "b.jpg", studentToken).statusCode());
        assertEquals(1, count("attendance"));
        assertEquals(1, count("student_faces"));
    }

    private int count(String table) {
        Integer c = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return c == null ? 0 : c;
    }

    private String login(String email, String password) throws Exception {
        HttpResponse<String> resp = postJson(
                "/api/auth/login",
                "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}",
                null
        );
        assertEquals(200, resp.statusCode(), "Login failed for " + email + ": " + resp.body());
        return resp.body().trim();
    }

    private void sendOtp(String token, String email) throws Exception {
        HttpResponse<String> resp = postJson(
                "/api/email-verification/send-otp",
                "{\"email\":\"" + email + "\"}",
                token
        );
        assertEquals(200, resp.statusCode(), "send-otp failed: " + resp.body());
    }

    private HttpResponse<String> verifyOtp(String token, String email, String otp) throws Exception {
        return postJson(
                "/api/email-verification/verify-otp",
                "{\"email\":\"" + email + "\",\"otp\":\"" + otp + "\"}",
                token
        );
    }

    private String lastEmailTo(String recipient) {
        for (int i = capturedEmails.size() - 1; i >= 0; i--) {
            SimpleMailMessage msg = capturedEmails.get(i);
            if (msg.getTo() != null && List.of(msg.getTo()).contains(recipient)) {
                return msg.getText();
            }
        }
        fail("No captured email found for recipient " + recipient);
        return "";
    }

    private String extractOtp(String body) {
        Matcher m = Pattern.compile("\\b(\\d{6})\\b").matcher(body);
        assertTrue(m.find(), "OTP not found in email body");
        return m.group(1);
    }

    private String extractActivationToken(String body) {
        Matcher m = Pattern.compile("/activate-account\\?token=([^\\s&]+)").matcher(body);
        assertTrue(m.find(), "Activation URL not found in email body");
        return m.group(1);
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl() + path)).GET();
        if (token != null) b.header("Authorization", "Bearer " + token);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postJson(String path, String json, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (token != null) b.header("Authorization", "Bearer " + token);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postMultipart(String path, byte[] jpeg, String filename, String token) throws Exception {
        return http.send(multipartRequest(baseUrl() + path, jpeg, filename, token), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest multipartRequest(String url, byte[] jpeg, String filename, String token) {
        String boundary = "----AttendEaseE2EBoundary7MA4YWxk";
        byte[] prefix = ("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                + "Content-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] suffix = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[prefix.length + jpeg.length + suffix.length];
        System.arraycopy(prefix, 0, body, 0, prefix.length);
        System.arraycopy(jpeg, 0, body, prefix.length, jpeg.length);
        System.arraycopy(suffix, 0, body, prefix.length + jpeg.length, suffix.length);

        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (token != null) b.header("Authorization", "Bearer " + token);
        return b.build();
    }

    private byte[] solidJpeg(int r, int g, int b) throws IOException {
        BufferedImage img = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = img.createGraphics();
        graphics.setColor(new Color(r, g, b));
        graphics.fillRect(0, 0, 64, 64);
        graphics.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }
}
