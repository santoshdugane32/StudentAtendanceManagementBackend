package com.example.attendance;

import com.example.attendance.entity.Role;
import com.example.attendance.entity.User;
import com.example.attendance.repository.TeacherAssignmentRepository;
import com.example.attendance.repository.UserRepository;
import com.example.attendance.service.FaceRecognitionClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class TeacherAssignmentHttpValidationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TeacherAssignmentRepository assignmentRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private JavaMailSender javaMailSender;

    @MockitoBean
    private FaceRecognitionClient faceRecognitionClient;

    private User teacher;
    private User student;
    private String adminToken;
    private String teacherToken;
    private String studentToken;

    @BeforeEach
    void setUp() throws Exception {
        createUser("Admin", "admin.val@test.local", "AdminPass123!", Role.ADMIN);
        teacher = createUser("Teacher", "teacher.val@test.local", "TeacherPass123!", Role.TEACHER);
        student = createUser("Student", "student.val@test.local", "StudentPass123!", Role.STUDENT);

        adminToken = login("admin.val@test.local", "AdminPass123!");
        teacherToken = login("teacher.val@test.local", "TeacherPass123!");
        studentToken = login("student.val@test.local", "StudentPass123!");
    }

    @Test
    void rejectsBlankDepartmentYearOrSection() throws Exception {
        for (String payload : new String[]{
                "[{\"department\":\"   \",\"year\":\"1st Year\",\"section\":\"A\"}]",
                "[{\"department\":\"CSE\",\"year\":\"\",\"section\":\"A\"}]",
                "[{\"department\":\"CSE\",\"year\":\"1st Year\",\"section\":\"   \"}]"
        }) {
            mockMvc.perform(put("/api/teachers/" + teacher.getId() + "/assignments")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.fieldErrors").isArray())
                    .andExpect(jsonPath("$.fieldErrors[0].field").exists());
        }
        assertEquals(0, assignmentRepository.findByTeacher_Id(teacher.getId()).size());
    }

    @Test
    void rejectsFieldsExceedingMaximumLengths() throws Exception {
        String tooLongDept = "D".repeat(101);
        String tooLongYear = "Y".repeat(51);
        String tooLongSection = "S".repeat(21);

        for (String payload : new String[]{
                "[{\"department\":\"" + tooLongDept + "\",\"year\":\"1st Year\",\"section\":\"A\"}]",
                "[{\"department\":\"CSE\",\"year\":\"" + tooLongYear + "\",\"section\":\"A\"}]",
                "[{\"department\":\"CSE\",\"year\":\"1st Year\",\"section\":\"" + tooLongSection + "\"}]"
        }) {
            mockMvc.perform(put("/api/teachers/" + teacher.getId() + "/assignments")
                            .header("Authorization", "Bearer " + adminToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.fieldErrors").isArray())
                    .andExpect(jsonPath("$.fieldErrors[0].field").exists());
        }
        assertEquals(0, assignmentRepository.findByTeacher_Id(teacher.getId()).size());
    }

    @Test
    void rejectsNullElementAndMalformedJsonBody() throws Exception {
        mockMvc.perform(put("/api/teachers/" + teacher.getId() + "/assignments")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[null]"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put("/api/teachers/" + teacher.getId() + "/assignments")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-valid-json"))
                .andExpect(status().isBadRequest());

        assertEquals(0, assignmentRepository.findByTeacher_Id(teacher.getId()).size());
    }

    @Test
    void rejectsNonexistentTeacherIdWith404() throws Exception {
        mockMvc.perform(put("/api/teachers/999999/assignments")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"department\":\"CSE\",\"year\":\"1st Year\",\"section\":\"A\"}]"))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsNonTeacherUserIdWith400() throws Exception {
        mockMvc.perform(put("/api/teachers/" + student.getId() + "/assignments")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"department\":\"CSE\",\"year\":\"1st Year\",\"section\":\"A\"}]"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsUnauthenticatedAndNonAdminRequests() throws Exception {
        String body = "[{\"department\":\"CSE\",\"year\":\"1st Year\",\"section\":\"A\"}]";

        mockMvc.perform(put("/api/teachers/" + teacher.getId() + "/assignments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));

        mockMvc.perform(put("/api/teachers/" + teacher.getId() + "/assignments")
                        .header("Authorization", "Bearer " + teacherToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(put("/api/teachers/" + teacher.getId() + "/assignments")
                        .header("Authorization", "Bearer " + studentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertEquals(0, assignmentRepository.findByTeacher_Id(teacher.getId()).size());
    }

    @Test
    void acceptsValidAdminAssignmentsAndDeduplicatesAliases() throws Exception {
        String body = "["
                + "{\"department\":\"Civil\",\"year\":\"1st Year\",\"section\":\"A\"},"
                + "{\"department\":\"CIVIL\",\"year\":\" 1st  Year \",\"section\":\"a\"},"
                + "{\"department\":\"CSE\",\"year\":\"3rd Year\",\"section\":\"B\"}"
                + "]";

        mockMvc.perform(put("/api/teachers/" + teacher.getId() + "/assignments")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].department").value("Civil"))
                .andExpect(jsonPath("$[1].department").value("CSE"));

        assertEquals(2, assignmentRepository.findByTeacher_Id(teacher.getId()).size());
    }

    private User createUser(String name, String email, String pw, Role role) {
        User u = new User();
        u.setName(name);
        u.setEmail(email);
        u.setPassword(passwordEncoder.encode(pw));
        u.setRole(role);
        u.setEnabled(true);
        return userRepository.saveAndFlush(u);
    }

    private String login(String email, String pw) throws Exception {
        return mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + pw + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString().trim();
    }
}
