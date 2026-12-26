package com.example.attendance;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.attendance.controller.AttendanceSettingsController;
import com.example.attendance.dto.LoginRequest;
import com.example.attendance.entity.AttendanceSettings;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.Student;
import com.example.attendance.entity.TeacherAssignment;
import com.example.attendance.entity.User;
import com.example.attendance.exception.DuplicateResourceException;
import com.example.attendance.exception.GlobalExceptionHandler;
import com.example.attendance.repository.AttendanceRepository;
import com.example.attendance.repository.StudentRepository;
import com.example.attendance.repository.TeacherAssignmentRepository;
import com.example.attendance.repository.UserRepository;
import com.example.attendance.service.AttendanceSettingsService;
import com.example.attendance.service.AuthService;
import com.example.attendance.service.AutomaticAbsenceService;
import com.example.attendance.service.EmailService;
import com.example.attendance.service.FaceRecognitionClient;
import com.example.attendance.service.JwtService;
import com.example.attendance.service.StudentService;
import org.junit.jupiter.api.Test;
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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class BackendPriority3HardeningTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private StudentRepository studentRepository;

    @Autowired
    private TeacherAssignmentRepository assignmentRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private JavaMailSender javaMailSender;

    @MockitoBean
    private FaceRecognitionClient faceRecognitionClient;

    @Test
    void automaticAbsenceServiceLogsSafeErrorWithoutSensitiveSmtpDetails() {
        StudentRepository studentRepo = mock(StudentRepository.class);
        AttendanceRepository attendanceRepo = mock(AttendanceRepository.class);
        AttendanceSettingsService settingsService = mock(AttendanceSettingsService.class);
        EmailService emailService = mock(EmailService.class);

        Student student = new Student();
        student.setId(42L);
        student.setFullName("Test Student");
        student.setEmail("private.student@example.local");
        student.setActive(true);

        AttendanceSettings settings = new AttendanceSettings();
        settings.setClosingTime(LocalTime.of(10, 0));
        settings.setWorkingDays("MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY");
        settings.setNotificationsEnabled(true);

        when(settingsService.getSettings()).thenReturn(settings);
        when(settingsService.isWorkingDay(any(DayOfWeek.class))).thenReturn(true);
        when(studentRepo.findAll()).thenReturn(List.of(student));
        when(attendanceRepo.existsByStudent_IdAndDate(eq(42L), any(LocalDate.class))).thenReturn(false);

        String sensitiveDetail = "smtp.secret.internal rejected private.student@example.local AUTH_INFO";
        doThrow(new MailSendException(sensitiveDetail))
                .when(emailService).sendEmail(anyString(), anyString(), anyString());

        Logger logger = (Logger) LoggerFactory.getLogger(AutomaticAbsenceService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            AutomaticAbsenceService service = new AutomaticAbsenceService(
                    studentRepo, attendanceRepo, settingsService, emailService);
            int marked = service.markAbsentStudentsForDate(
                    LocalDate.of(2026, 12, 22),
                    LocalDate.of(2026, 12, 22),
                    LocalTime.of(18, 0)
            );
            assertEquals(1, marked);
            verify(attendanceRepo).save(any());

            List<ILoggingEvent> errorEvents = appender.list.stream()
                    .filter(e -> e.getFormattedMessage().contains("Failed to send absence email"))
                    .toList();
            assertEquals(1, errorEvents.size());
            ILoggingEvent event = errorEvents.get(0);
            assertTrue(event.getFormattedMessage().contains("MailSendException"));
            assertFalse(event.getFormattedMessage().contains("smtp.secret.internal"));
            assertFalse(event.getFormattedMessage().contains("private.student@example.local"));
            assertNull(event.getThrowableProxy());
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void authServiceAndStudentServiceHandleLegacyMixedCaseEmailsConsistently() {
        UserRepository userRepo = mock(UserRepository.class);
        StudentRepository studentRepo = mock(StudentRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtService jwtService = mock(JwtService.class);
        EmailService emailService = mock(EmailService.class);

        User legacyUser = new User();
        legacyUser.setEmail("Legacy.User@Example.COM");
        legacyUser.setPassword("hashed-pw");
        legacyUser.setRole(Role.TEACHER);
        legacyUser.setEnabled(true);

        when(userRepo.findByEmail("legacy.user@example.com")).thenReturn(Optional.empty());
        when(userRepo.findByEmailIgnoreCase("legacy.user@example.com")).thenReturn(Optional.of(legacyUser));
        when(encoder.matches("CorrectPass!", "hashed-pw")).thenReturn(true);
        when(jwtService.generateToken("Legacy.User@Example.COM", "TEACHER")).thenReturn("legacy-jwt");

        AuthService authService = new AuthService(userRepo, encoder, jwtService);
        assertEquals(
                "legacy-jwt",
                authService.login(new LoginRequest("LEGACY.USER@example.com", "CorrectPass!"))
        );

        when(studentRepo.existsByRollNumber("R-900")).thenReturn(false);
        when(userRepo.existsByEmail("legacy.user@example.com")).thenReturn(false);
        StudentService studentService = new StudentService(
                studentRepo, userRepo, encoder, emailService, "https://app.example.org");

        Student duplicateStudent = new Student();
        duplicateStudent.setRollNumber("R-900");
        duplicateStudent.setFullName("New Student");
        duplicateStudent.setEmail("Legacy.User@Example.COM");

        assertThrows(DuplicateResourceException.class, () -> studentService.addStudent(duplicateStudent));
        verify(studentRepo, never()).save(any());
        verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());
    }

    @Test
    void emailTestAbsenceNotificationIsPostOnlyAndAdminOnly() throws Exception {
        createUser("Admin", "admin.p3@test.local", "AdminPass123!", Role.ADMIN);
        createUser("Teacher", "teacher.p3@test.local", "TeacherPass123!", Role.TEACHER);
        createUser("Student", "student.p3@test.local", "StudentPass123!", Role.STUDENT);

        String adminToken = login("admin.p3@test.local", "AdminPass123!");
        String teacherToken = login("teacher.p3@test.local", "TeacherPass123!");
        String studentToken = login("student.p3@test.local", "StudentPass123!");

        mockMvc.perform(get("/api/email/test-absence-notification")
                        .param("to", "dest@test.local")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isMethodNotAllowed());

        mockMvc.perform(post("/api/email/test-absence-notification")
                        .param("to", "dest@test.local")
                        .header("Authorization", "Bearer " + teacherToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/email/test-absence-notification")
                        .param("to", "dest@test.local")
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isForbidden());

        verify(javaMailSender, never()).send(any(SimpleMailMessage.class));

        mockMvc.perform(post("/api/email/test-absence-notification")
                        .param("to", "dest@test.local")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());

        verify(javaMailSender, times(1)).send(any(SimpleMailMessage.class));
    }

    @Test
    void teacherReceivesIdentical403ForOutOfScopeAndNonexistentStudentIds() throws Exception {
        createUser("Admin", "admin.priv@test.local", "AdminPass123!", Role.ADMIN);
        User assignedTeacher = createUser("Assigned", "t.assigned.priv@test.local", "TeacherPass123!", Role.TEACHER);
        createUser("Unassigned", "t.unassigned.priv@test.local", "TeacherPass123!", Role.TEACHER);
        createUser("Student", "s.in.priv@test.local", "StudentPass123!", Role.STUDENT);

        assignmentRepository.saveAndFlush(new TeacherAssignment(assignedTeacher, "CSE", "1st Year", "A"));

        Student inScope = createStudent("P3-1", "In Scope", "s.in.priv@test.local", "CSE", "1st Year", "A");
        Student outOfScope = createStudent("P3-2", "Out Scope", "s.out.priv@test.local", "ECE", "2nd Year", "B");

        String adminToken = login("admin.priv@test.local", "AdminPass123!");
        String assignedToken = login("t.assigned.priv@test.local", "TeacherPass123!");
        String unassignedToken = login("t.unassigned.priv@test.local", "TeacherPass123!");
        String studentToken = login("s.in.priv@test.local", "StudentPass123!");

        long nonexistentId = 999999L;

        // Assigned teacher: 200 in scope, identical 403 for out-of-scope and nonexistent ID.
        mockMvc.perform(get("/api/attendance/student/" + inScope.getId())
                        .header("Authorization", "Bearer " + assignedToken))
                .andExpect(status().isOk());

        MvcResult outRes = mockMvc.perform(get("/api/attendance/student/" + outOfScope.getId())
                        .header("Authorization", "Bearer " + assignedToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andReturn();

        MvcResult missingRes = mockMvc.perform(get("/api/attendance/student/" + nonexistentId)
                        .header("Authorization", "Bearer " + assignedToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andReturn();

        assertEquals(
                outRes.getResponse().getContentAsString()
                        .replace(String.valueOf(outOfScope.getId()), "{id}")
                        .replaceFirst("\"timestamp\":\"[^\"]+\"", "\"timestamp\":\"T\""),
                missingRes.getResponse().getContentAsString()
                        .replace(String.valueOf(nonexistentId), "{id}")
                        .replaceFirst("\"timestamp\":\"[^\"]+\"", "\"timestamp\":\"T\"")
        );

        // Unassigned teacher: 403 for both existing and nonexistent ID.
        mockMvc.perform(get("/api/attendance/student/" + inScope.getId())
                        .header("Authorization", "Bearer " + unassignedToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/attendance/student/" + nonexistentId)
                        .header("Authorization", "Bearer " + unassignedToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // ADMIN retains 404 for nonexistent student; STUDENT retains 403 for nonexistent/other.
        mockMvc.perform(get("/api/attendance/student/" + nonexistentId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/attendance/student/" + nonexistentId)
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/attendance/student/" + outOfScope.getId())
                        .header("Authorization", "Bearer " + studentToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void attendanceSettingsControllerValidatesInputAndPreservesValidUpdates() throws Exception {
        AttendanceSettingsService settingsService = mock(AttendanceSettingsService.class);
        AttendanceSettings saved = new AttendanceSettings();
        saved.setId(1L);
        saved.setClosingTime(LocalTime.of(18, 0));
        saved.setWorkingDays("MONDAY,TUESDAY");
        saved.setNotificationsEnabled(true);
        when(settingsService.updateSettings(LocalTime.of(18, 0), "MONDAY,TUESDAY", true))
                .thenReturn(saved);

        MockMvc standalone = MockMvcBuilders
                .standaloneSetup(new AttendanceSettingsController(settingsService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        // Missing closingTime -> 400 VALIDATION_ERROR
        standalone.perform(put("/api/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workingDays\":\"MONDAY\",\"notificationsEnabled\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        // Blank workingDays -> 400 VALIDATION_ERROR
        standalone.perform(put("/api/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"closingTime\":\"18:00\",\"workingDays\":\"   \",\"notificationsEnabled\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        // Oversized workingDays -> 400 VALIDATION_ERROR
        String tooLong = "MONDAY,".repeat(20);
        standalone.perform(put("/api/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"closingTime\":\"18:00\",\"workingDays\":\"" + tooLong + "\",\"notificationsEnabled\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        // Valid payload -> 200 OK
        standalone.perform(put("/api/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"closingTime\":\"18:00\",\"workingDays\":\"MONDAY,TUESDAY\",\"notificationsEnabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workingDays").value("MONDAY,TUESDAY"))
                .andExpect(jsonPath("$.notificationsEnabled").value(true));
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

    private Student createStudent(String roll, String name, String email, String dept, String year, String section) {
        Student s = new Student();
        s.setRollNumber(roll);
        s.setFullName(name);
        s.setEmail(email);
        s.setDepartment(dept);
        s.setYear(year);
        s.setSection(section);
        s.setActive(true);
        s.setEmailVerified(true);
        return studentRepository.saveAndFlush(s);
    }

    private String login(String email, String pw) throws Exception {
        return mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + pw + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString().trim();
    }
}
