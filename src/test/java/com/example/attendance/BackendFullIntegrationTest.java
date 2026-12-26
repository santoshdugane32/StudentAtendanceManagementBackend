package com.example.attendance;

import com.example.attendance.entity.Role;
import com.example.attendance.entity.Student;
import com.example.attendance.entity.TeacherAssignment;
import com.example.attendance.entity.User;
import com.example.attendance.repository.AttendanceRepository;
import com.example.attendance.repository.StudentRepository;
import com.example.attendance.repository.TeacherAssignmentRepository;
import com.example.attendance.repository.UserRepository;
import com.example.attendance.scheduler.AutomaticAbsenceScheduler;
import com.example.attendance.scheduler.AutomaticAbsenceStartup;
import com.example.attendance.service.AccountActivationService;
import com.example.attendance.service.FaceRecognitionClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class BackendFullIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private StudentRepository studentRepository;

    @Autowired
    private AttendanceRepository attendanceRepository;

    @Autowired
    private TeacherAssignmentRepository teacherAssignmentRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private JavaMailSender javaMailSender;

    @MockitoBean
    private FaceRecognitionClient faceRecognitionClient;

    private Student student1;
    private Student student2;
    private Student inactiveStudent;
    private String adminToken;
    private String teacherToken;
    private String student1Token;

    @BeforeEach
    void setUp() throws Exception {
        // Hard safety guard: refuse to run if not connected to isolated in-memory H2.
        try (Connection conn = dataSource.getConnection()) {
            String jdbcUrl = conn.getMetaData().getURL();
            assertTrue(
                    jdbcUrl.startsWith("jdbc:h2:mem:"),
                    "Refusing to run integration tests against non-H2 database: " + jdbcUrl
            );
        }

        // Confirm startup catch-up and scheduled absence jobs are disabled in test profile.
        assertEquals(0, applicationContext.getBeansOfType(AutomaticAbsenceStartup.class).size());
        assertEquals(0, applicationContext.getBeansOfType(AutomaticAbsenceScheduler.class).size());

        createUser("Admin", "admin.int@test.local", "AdminPass123!", Role.ADMIN, true, null, null);
        User teacherUser = createUser("Teacher", "teacher.int@test.local", "TeacherPass123!", Role.TEACHER, true, null, null);
        createUser("Student One", "s1.int@test.local", "StudentPass123!", Role.STUDENT, true, null, null);
        createUser("Student Two", "s2.int@test.local", "StudentPass123!", Role.STUDENT, true, null, null);

        student1 = createStudent("INT-001", "Student One", "s1.int@test.local", true);
        student2 = createStudent("INT-002", "Student Two", "s2.int@test.local", true);
        inactiveStudent = createStudent("INT-003", "Inactive Student", "s3.int@test.local", false);

        teacherAssignmentRepository.saveAndFlush(
                new TeacherAssignment(teacherUser, student1.getDepartment(), student1.getYear(), student1.getSection())
        );

        adminToken = login("admin.int@test.local", "AdminPass123!");
        teacherToken = login("teacher.int@test.local", "TeacherPass123!");
        student1Token = login("s1.int@test.local", "StudentPass123!");
    }

    @Test
    void rbacOwnershipAttendanceDtoValidationAndRateLimitingWorkEndToEnd() throws Exception {
        String today = LocalDate.now(ZoneId.of("Asia/Kolkata")).toString();

        // 1. Unauthenticated request returns 401 SESSION_EXPIRED JSON.
        mockMvc.perform(get("/api/students"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));

        // 2. Wrong password and unknown email return identical 401 generic error.
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"missing.int@test.local\",\"password\":\"nope\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));

        // 3. STUDENT denied on admin/teacher endpoints.
        mockMvc.perform(get("/api/settings")
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(put("/api/settings")
                        .header("Authorization", "Bearer " + student1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"closingTime\":\"18:00\",\"workingDays\":\"MONDAY\",\"notificationsEnabled\":false}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/attendance")
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/attendance")
                        .header("Authorization", "Bearer " + student1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"studentId\":" + student1.getId() + ",\"date\":\"" + today + "\",\"status\":\"PRESENT\"}"))
                .andExpect(status().isForbidden());

        // 4. TEACHER marks attendance (201), duplicate rejected (409), inactive rejected (400).
        mockMvc.perform(post("/api/attendance")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"studentId\":" + student1.getId() + ",\"date\":\"" + today + "\",\"status\":\"PRESENT\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.studentId").value(student1.getId()));

        mockMvc.perform(post("/api/attendance")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"studentId\":" + student1.getId() + ",\"date\":\"" + today + "\",\"status\":\"PRESENT\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ATTENDANCE_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.message").value(containsString("Attendance already exists")));

        mockMvc.perform(post("/api/attendance")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"studentId\":" + inactiveStudent.getId() + ",\"date\":\"" + today + "\",\"status\":\"PRESENT\"}"))
                .andExpect(status().isBadRequest());

        // 5. Ownership: STUDENT1 reads own attendance (200), denied on STUDENT2 (403).
        mockMvc.perform(get("/api/attendance/student/" + student1.getId())
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].studentId").value(student1.getId()));

        mockMvc.perform(get("/api/attendance/student/" + student2.getId())
                        .header("Authorization", "Bearer " + student1Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // 6. TEACHER denied on settings & delete.
        mockMvc.perform(get("/api/settings")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isForbidden());

        Long attId = attendanceRepository.findAll().get(0).getId();
        mockMvc.perform(delete("/api/attendance/" + attId)
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isForbidden());

        // 7. ADMIN updates settings (200), validates StudentUpdateRequest (400), preserves rollNumber.
        mockMvc.perform(put("/api/settings")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"closingTime\":\"17:30\",\"workingDays\":\"MONDAY,TUESDAY\",\"notificationsEnabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notificationsEnabled").value(false));

        mockMvc.perform(put("/api/students/" + student1.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"\",\"email\":\"not-valid\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors").isArray());

        mockMvc.perform(put("/api/students/" + student1.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Student One Updated\",\"email\":\"s1.int@test.local\",\"rollNumber\":\"HACKED-999\",\"department\":\"CS\",\"year\":\"3\",\"section\":\"A\",\"active\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fullName").value("Student One Updated"))
                .andExpect(jsonPath("$.rollNumber").value("INT-001"));

        // 8. Face registration requires ADMIN and uses mocked FaceRecognitionClient.
        MockMultipartFile img = new MockMultipartFile("file", "f.jpg", "image/jpeg", new byte[]{1, 2, 3});
        when(faceRecognitionClient.registerFace(any(), any(), anyString(), anyString()))
                .thenReturn(Map.of("success", true, "student_id", student1.getId(), "embedding_dimensions", 512, "message", "ok"));

        mockMvc.perform(multipart("/api/students/" + student1.getId() + "/face")
                        .file(img)
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(multipart("/api/students/" + student1.getId() + "/face")
                        .file(img)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        // 9. ADMIN can delete attendance (204).
        mockMvc.perform(delete("/api/attendance/" + attId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        // 10. Teacher activation flow: activate once, login works, reuse rejected.
        createUser(
                "New Teacher",
                "new.teacher@test.local",
                "placeholder-random",
                Role.TEACHER,
                false,
                "int-act-token-123",
                Instant.now().plusSeconds(3600)
        );
        mockMvc.perform(post("/api/auth/activate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"int-act-token-123\",\"password\":\"FreshPass123!\"}"))
                .andExpect(status().isOk());

        assertNotNull(login("new.teacher@test.local", "FreshPass123!"));

        mockMvc.perform(post("/api/auth/activate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"int-act-token-123\",\"password\":\"OtherPass123!\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_ACTIVATION_TOKEN"));

        // 11. Login rate limit triggers 429 RATE_LIMITED after 5 failures on same (IP, email).
        String rateBody = "{\"email\":\"bruteforce.int@test.local\",\"password\":\"bad\"}";
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(rateBody))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        }
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rateBody))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));

        // Confirm zero real SMTP calls occurred during the entire test.
        verifyNoInteractions(javaMailSender);
    }

    @Test
    void studentEmailUpdateSyncsLinkedUserSoStudentMeAndOwnershipKeepWorking() throws Exception {
        mockMvc.perform(put("/api/students/" + student1.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Student One\",\"email\":\"s1.moved@test.local\",\"department\":\"CS\",\"year\":\"3\",\"section\":\"A\",\"active\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("s1.moved@test.local"));

        assertTrue(userRepository.findByEmail("s1.int@test.local").isEmpty());
        assertTrue(userRepository.findByEmail("s1.moved@test.local").isPresent());

        String movedToken = login("s1.moved@test.local", "StudentPass123!");
        mockMvc.perform(get("/api/students/me")
                        .header("Authorization", "Bearer " + movedToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(student1.getId()))
                .andExpect(jsonPath("$.email").value("s1.moved@test.local"));

        mockMvc.perform(get("/api/attendance/student/" + student1.getId())
                        .header("Authorization", "Bearer " + movedToken))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/attendance/student/" + student2.getId())
                        .header("Authorization", "Bearer " + movedToken))
                .andExpect(status().isForbidden());
    }

    private User createUser(
            String name, String email, String rawPw, Role role,
            boolean enabled, String token, Instant expiry) {
        User u = new User();
        u.setName(name);
        u.setEmail(email);
        u.setPassword(passwordEncoder.encode(rawPw));
        u.setRole(role);
        u.setEnabled(enabled);
        u.setActivationToken(token == null ? null : AccountActivationService.hashToken(token));
        u.setActivationTokenExpiry(expiry);
        return userRepository.save(u);
    }

    private Student createStudent(String roll, String name, String email, boolean active) {
        Student s = new Student();
        s.setRollNumber(roll);
        s.setFullName(name);
        s.setEmail(email);
        s.setDepartment("CS");
        s.setYear("3");
        s.setSection("A");
        s.setActive(active);
        s.setEmailVerified(true);
        return studentRepository.save(s);
    }

    private String login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return result.getResponse().getContentAsString().trim();
    }
}
