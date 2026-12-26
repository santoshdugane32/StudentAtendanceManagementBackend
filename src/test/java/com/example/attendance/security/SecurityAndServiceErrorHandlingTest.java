package com.example.attendance.security;

import com.example.attendance.controller.EmailTestController;
import com.example.attendance.dto.AttendanceRequest;
import com.example.attendance.dto.LoginRequest;
import com.example.attendance.dto.StudentUpdateRequest;
import com.example.attendance.dto.TeacherCreateRequest;
import com.example.attendance.entity.Attendance;
import com.example.attendance.entity.AttendanceStatus;
import com.example.attendance.entity.Role;
import com.example.attendance.entity.Student;
import com.example.attendance.entity.User;
import com.example.attendance.exception.DuplicateResourceException;
import com.example.attendance.exception.ResourceNotFoundException;
import com.example.attendance.repository.AttendanceRepository;
import com.example.attendance.repository.StudentRepository;
import com.example.attendance.repository.TeacherAssignmentRepository;
import com.example.attendance.repository.UserRepository;
import com.example.attendance.service.AttendanceService;
import com.example.attendance.service.AuthService;
import com.example.attendance.service.EmailOtpService;
import com.example.attendance.service.EmailService;
import com.example.attendance.service.JwtService;
import com.example.attendance.service.StudentService;
import com.example.attendance.service.TeacherService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class SecurityAndServiceErrorHandlingTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void jwtFilterReturnsJson401WithoutEchoingToken() throws Exception {
        JwtService jwtService = mock(JwtService.class);
        String fakeToken = "fake-jwt-value-should-never-echo";
        when(jwtService.isTokenValid(fakeToken)).thenReturn(false);

        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(
                jwtService,
                new SecurityErrorResponseWriter(new ObjectMapper()),
                mock(UserRepository.class)
        );

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/students");
        request.addHeader("Authorization", "Bearer " + fakeToken);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentType().startsWith("application/json"));
        String body = response.getContentAsString();
        assertTrue(body.contains("\"status\":401"));
        assertTrue(body.contains("\"code\":\"SESSION_EXPIRED\""));
        assertTrue(body.contains("Your session has expired. Please log in again."));
        assertFalse(body.contains(fakeToken));
    }

    @Test
    void jwtFilterRejectsDeletedDisabledRoleChangedAndDbFailureFailClosed() throws Exception {
        JwtService jwtService = mock(JwtService.class);
        UserRepository userRepo = mock(UserRepository.class);
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(
                jwtService,
                new SecurityErrorResponseWriter(new ObjectMapper()),
                userRepo
        );

        when(jwtService.isTokenValid("tok")).thenReturn(true);
        when(jwtService.extractEmail("tok")).thenReturn("user@example.com");
        when(jwtService.extractRole("tok")).thenReturn("ADMIN");

        // 1. Deleted user -> 401 SESSION_EXPIRED
        when(userRepo.findByEmailIgnoreCase("user@example.com")).thenReturn(Optional.empty());
        MockHttpServletResponse deletedRes = runJwtFilter(filter, "tok");
        assertEquals(401, deletedRes.getStatus());
        assertTrue(deletedRes.getContentAsString().contains("\"code\":\"SESSION_EXPIRED\""));
        assertNull(SecurityContextHolder.getContext().getAuthentication());

        // 2. Disabled user -> 401 SESSION_EXPIRED
        User disabled = new User();
        disabled.setEmail("user@example.com");
        disabled.setRole(Role.ADMIN);
        disabled.setEnabled(false);
        when(userRepo.findByEmailIgnoreCase("user@example.com")).thenReturn(Optional.of(disabled));
        MockHttpServletResponse disabledRes = runJwtFilter(filter, "tok");
        assertEquals(401, disabledRes.getStatus());
        assertTrue(disabledRes.getContentAsString().contains("\"code\":\"SESSION_EXPIRED\""));
        assertNull(SecurityContextHolder.getContext().getAuthentication());

        // 3. Role changed (token says ADMIN, DB says TEACHER) -> 401 SESSION_EXPIRED
        User demoted = new User();
        demoted.setEmail("user@example.com");
        demoted.setRole(Role.TEACHER);
        demoted.setEnabled(true);
        when(userRepo.findByEmailIgnoreCase("user@example.com")).thenReturn(Optional.of(demoted));
        MockHttpServletResponse roleRes = runJwtFilter(filter, "tok");
        assertEquals(401, roleRes.getStatus());
        assertTrue(roleRes.getContentAsString().contains("\"code\":\"SESSION_EXPIRED\""));
        assertNull(SecurityContextHolder.getContext().getAuthentication());

        // 4. Database error -> 503 AUTH_SERVICE_UNAVAILABLE (fail closed, no DB internals leaked)
        when(userRepo.findByEmailIgnoreCase("user@example.com"))
                .thenThrow(new org.springframework.dao.QueryTimeoutException("internal-db-host-secret"));
        MockHttpServletResponse dbErrRes = runJwtFilter(filter, "tok");
        assertEquals(503, dbErrRes.getStatus());
        assertTrue(dbErrRes.getContentAsString().contains("\"code\":\"AUTH_SERVICE_UNAVAILABLE\""));
        assertFalse(dbErrRes.getContentAsString().contains("internal-db-host-secret"));
        assertNull(SecurityContextHolder.getContext().getAuthentication());

        // 5. Valid active user with matching role -> proceeds with DB authority
        User active = new User();
        active.setEmail("user@example.com");
        active.setRole(Role.ADMIN);
        active.setEnabled(true);
        doReturn(Optional.of(active)).when(userRepo).findByEmailIgnoreCase("user@example.com");
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletRequest okReq = new MockHttpServletRequest("GET", "/api/teachers");
        okReq.addHeader("Authorization", "Bearer tok");
        MockHttpServletResponse okRes = new MockHttpServletResponse();
        filter.doFilter(okReq, okRes, chain);
        assertEquals(200, okRes.getStatus());
        assertNotNull(chain.getRequest());
        assertNotNull(SecurityContextHolder.getContext().getAuthentication());
        assertTrue(SecurityContextHolder.getContext().getAuthentication().getAuthorities()
                .contains(new SimpleGrantedAuthority("ROLE_ADMIN")));
    }

    private MockHttpServletResponse runJwtFilter(JwtAuthenticationFilter filter, String token) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/teachers");
        req.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        return res;
    }

    @Test
    void authServiceThrowsBadCredentialsAndDisabledExceptions() {
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        JwtService jwtService = mock(JwtService.class);

        AuthService authService = new AuthService(userRepo, encoder, jwtService);

        when(userRepo.findByEmail("missing@example.com")).thenReturn(Optional.empty());
        assertThrows(
                BadCredentialsException.class,
                () -> authService.login(new LoginRequest("missing@example.com", "pw"))
        );

        User inactive = new User();
        inactive.setEmail("inactive@example.com");
        inactive.setPassword("hashed-inactive");
        inactive.setEnabled(false);
        when(userRepo.findByEmail("inactive@example.com")).thenReturn(Optional.of(inactive));
        when(encoder.matches("pw", "hashed-inactive")).thenReturn(true);
        // Anti-enumeration: disabled accounts return the same BadCredentialsException as wrong passwords.
        assertThrows(
                BadCredentialsException.class,
                () -> authService.login(new LoginRequest("inactive@example.com", "pw"))
        );

        User active = new User();
        active.setEmail("active@example.com");
        active.setPassword("hashed");
        active.setRole(Role.STUDENT);
        active.setEnabled(true);
        when(userRepo.findByEmail("active@example.com")).thenReturn(Optional.of(active));
        when(encoder.matches("wrong", "hashed")).thenReturn(false);
        assertThrows(
                BadCredentialsException.class,
                () -> authService.login(new LoginRequest("active@example.com", "wrong"))
        );

        when(encoder.matches("correct", "hashed")).thenReturn(true);
        when(jwtService.generateToken("active@example.com", "STUDENT")).thenReturn("jwt-ok");
        assertEquals("jwt-ok", authService.login(new LoginRequest("active@example.com", "correct")));
    }

    @Test
    void attendanceServiceThrows404And409WithExpectedPhrase() {
        AttendanceRepository attendanceRepo = mock(AttendanceRepository.class);
        StudentRepository studentRepo = mock(StudentRepository.class);
        AttendanceService service = new AttendanceService(attendanceRepo, studentRepo);

        LocalDate today = LocalDate.of(2026, 12, 22);
        Student student = new Student();
        student.setId(1L);
        student.setFullName("Test Student");

        when(studentRepo.findById(99L)).thenReturn(Optional.empty());
        assertThrows(
                ResourceNotFoundException.class,
                () -> service.markAttendance(new AttendanceRequest(99L, today, AttendanceStatus.PRESENT))
        );

        when(attendanceRepo.findById(55L)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.getAttendanceById(55L));

        when(studentRepo.findById(1L)).thenReturn(Optional.of(student));
        when(attendanceRepo.existsByStudent_IdAndDate(1L, today)).thenReturn(true);
        DuplicateResourceException createDup = assertThrows(
                DuplicateResourceException.class,
                () -> service.markAttendance(new AttendanceRequest(1L, today, AttendanceStatus.PRESENT))
        );
        assertTrue(createDup.getMessage().contains("Attendance already exists"));

        Attendance existing = new Attendance();
        existing.setId(10L);
        when(attendanceRepo.findById(10L)).thenReturn(Optional.of(existing));
        when(attendanceRepo.existsByStudent_IdAndDateAndIdNot(1L, today, 10L)).thenReturn(true);
        DuplicateResourceException updateDup = assertThrows(
                DuplicateResourceException.class,
                () -> service.updateAttendance(10L, new AttendanceRequest(1L, today, AttendanceStatus.ABSENT))
        );
        assertTrue(updateDup.getMessage().contains("Attendance already exists"));
    }

    @Test
    void studentAndTeacherServicesThrow409OnDuplicatesAnd404WhenMissing() {
        StudentRepository studentRepo = mock(StudentRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        EmailService emailService = mock(EmailService.class);
        EmailOtpService otpService = mock(EmailOtpService.class);

        StudentService studentService = new StudentService(
                studentRepo, userRepo, encoder, emailService, "http://localhost:5173");

        Student duplicateRoll = new Student();
        duplicateRoll.setRollNumber("R100");
        duplicateRoll.setFullName("Student A");
        duplicateRoll.setEmail("a@example.com");
        when(studentRepo.existsByRollNumber("R100")).thenReturn(true);
        assertThrows(DuplicateResourceException.class, () -> studentService.addStudent(duplicateRoll));

        when(studentRepo.existsByRollNumber("R101")).thenReturn(false);
        when(userRepo.existsByEmail("a@example.com")).thenReturn(true);
        Student duplicateUserEmail = new Student();
        duplicateUserEmail.setRollNumber("R101");
        duplicateUserEmail.setFullName("Student A");
        duplicateUserEmail.setEmail("a@example.com");
        assertThrows(DuplicateResourceException.class, () -> studentService.addStudent(duplicateUserEmail));

        Student existing = new Student();
        existing.setId(1L);
        existing.setEmail("old@example.com");
        Student taken = new Student();
        taken.setId(2L);
        taken.setEmail("taken@example.com");
        when(studentRepo.findById(1L)).thenReturn(Optional.of(existing));
        when(studentRepo.findByEmailIgnoreCase("taken@example.com")).thenReturn(Optional.of(taken));
        StudentUpdateRequest updateReq = new StudentUpdateRequest(
                "Updated Name", "taken@example.com", "CS", "2", "A", true);
        assertThrows(DuplicateResourceException.class, () -> studentService.updateStudent(1L, updateReq));

        when(studentRepo.findById(77L)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> studentService.getStudentById(77L));

        TeacherService teacherService = new TeacherService(
                userRepo, mock(TeacherAssignmentRepository.class), encoder, otpService, emailService, "http://localhost:5173");
        when(otpService.isEmailVerified("t@example.com")).thenReturn(true);
        when(userRepo.existsByEmail("t@example.com")).thenReturn(true);
        assertThrows(
                DuplicateResourceException.class,
                () -> teacherService.createTeacher(new TeacherCreateRequest("Teacher", "t@example.com", "CS"))
        );
    }

    @Test
    void emailTestControllerRestrictsBothEndpointsToAdminOnly() {
        try (AnnotationConfigApplicationContext ctx =
                     new AnnotationConfigApplicationContext(MethodSecurityTestConfig.class)) {

            EmailTestController controller = ctx.getBean(EmailTestController.class);
            EmailService emailService = ctx.getBean(EmailService.class);

            setRole("ROLE_STUDENT");
            assertThrows(AccessDeniedException.class, () -> controller.sendTestEmail("student@example.com"));
            assertThrows(AccessDeniedException.class, () -> controller.testAbsenceNotification("student@example.com"));

            setRole("ROLE_TEACHER");
            assertThrows(AccessDeniedException.class, () -> controller.sendTestEmail("teacher@example.com"));
            assertThrows(AccessDeniedException.class, () -> controller.testAbsenceNotification("teacher@example.com"));

            verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());

            setRole("ROLE_ADMIN");
            assertEquals(200, controller.sendTestEmail("admin@example.com").getStatusCode().value());
            assertEquals(200, controller.testAbsenceNotification("admin@example.com").getStatusCode().value());
            verify(emailService, times(2)).sendEmail(any(), any(), any());
        }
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

    @Configuration
    @EnableMethodSecurity
    static class MethodSecurityTestConfig {
        @Bean
        EmailService emailService() {
            return mock(EmailService.class);
        }

        @Bean
        EmailTestController emailTestController(EmailService emailService) {
            return new EmailTestController(emailService);
        }
    }
}
