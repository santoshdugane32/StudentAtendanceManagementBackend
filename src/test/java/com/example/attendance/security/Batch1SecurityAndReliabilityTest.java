package com.example.attendance.security;

import com.example.attendance.controller.AttendanceController;
import com.example.attendance.controller.AttendanceSettingsController;
import com.example.attendance.dto.AttendanceRequest;
import com.example.attendance.dto.AttendanceResponse;
import com.example.attendance.entity.Attendance;
import com.example.attendance.entity.AttendanceSettings;
import com.example.attendance.entity.AttendanceStatus;
import com.example.attendance.entity.Student;
import com.example.attendance.repository.AttendanceRepository;
import com.example.attendance.repository.StudentRepository;
import com.example.attendance.scheduler.AbsenceProcessingGuard;
import com.example.attendance.scheduler.AutomaticAbsenceScheduler;
import com.example.attendance.service.AttendanceService;
import com.example.attendance.service.AttendanceSettingsService;
import com.example.attendance.service.AutomaticAbsenceService;
import com.example.attendance.service.EmailService;
import com.example.attendance.service.FaceRecognitionClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Method;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class Batch1SecurityAndReliabilityTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void attendanceEndpointsEnforceRoleAuthorizationAndStudentOwnership() {
        try (AnnotationConfigApplicationContext ctx =
                     new AnnotationConfigApplicationContext(SecurityTestConfig.class)) {

            AttendanceController controller = ctx.getBean(AttendanceController.class);
            AttendanceService service = ctx.getBean(AttendanceService.class);
            AttendanceSettingsController settingsController = ctx.getBean(AttendanceSettingsController.class);

            LocalDate todayIst = LocalDate.now(ZoneId.of("Asia/Kolkata"));
            AttendanceRequest req = new AttendanceRequest(1L, todayIst, AttendanceStatus.PRESENT);
            MockMultipartFile faceFile = new MockMultipartFile(
                    "file", "face.jpg", "image/jpeg", new byte[]{1, 2, 3});

            // 1. STUDENT blocked on all admin/teacher endpoints.
            Authentication studentAuth = setAuth("student1@example.com", "ROLE_STUDENT");
            assertThrows(AccessDeniedException.class, () -> controller.markAttendance(req, studentAuth));
            assertThrows(AccessDeniedException.class, () -> controller.markAttendanceByFace(faceFile, studentAuth));
            assertThrows(AccessDeniedException.class, () -> controller.updateAttendance(1L, req, studentAuth));
            assertThrows(AccessDeniedException.class, () -> controller.deleteAttendance(1L));
            assertThrows(AccessDeniedException.class, () -> controller.getAllAttendance(studentAuth));
            assertThrows(AccessDeniedException.class, () -> controller.getAttendanceById(1L, studentAuth));
            assertThrows(AccessDeniedException.class, () -> controller.getAttendanceByDate(todayIst, studentAuth));
            assertThrows(AccessDeniedException.class, () -> controller.getTodaySummary(studentAuth));
            assertThrows(AccessDeniedException.class, settingsController::getSettings);
            assertThrows(
                    AccessDeniedException.class,
                    () -> settingsController.updateSettings(
                            new AttendanceSettingsController.SettingsRequest(
                                    LocalTime.of(18, 0), "MONDAY", false))
            );

            // 2. TEACHER allowed on attendance reads/writes (not delete) and blocked on settings.
            Authentication teacherAuth = setAuth("teacher@example.com", "ROLE_TEACHER");
            when(service.getAllAttendanceForPrincipal(teacherAuth)).thenReturn(List.of());
            assertDoesNotThrow(() -> controller.getAllAttendance(teacherAuth));
            assertDoesNotThrow(() -> controller.getAttendanceByDate(todayIst, teacherAuth));
            assertDoesNotThrow(() -> controller.getTodaySummary(teacherAuth));
            assertThrows(AccessDeniedException.class, () -> controller.deleteAttendance(1L));
            assertThrows(AccessDeniedException.class, settingsController::getSettings);
            assertThrows(
                    AccessDeniedException.class,
                    () -> settingsController.updateSettings(
                            new AttendanceSettingsController.SettingsRequest(
                                    LocalTime.of(18, 0), "MONDAY", false))
            );

            // 3. ADMIN allowed on all attendance endpoints including delete and settings.
            Authentication adminAuth = setAuth("admin@example.com", "ROLE_ADMIN");
            assertDoesNotThrow(() -> controller.deleteAttendance(1L));
            assertDoesNotThrow(settingsController::getSettings);
            assertDoesNotThrow(() -> settingsController.updateSettings(
                    new AttendanceSettingsController.SettingsRequest(
                            LocalTime.of(17, 15), "MONDAY,TUESDAY", true)));

            // 4. Timezone check on summary/today.
            when(service.countAttendanceByDateAndStatusForPrincipal(
                    eq(todayIst), eq(AttendanceStatus.PRESENT), eq(adminAuth)))
                    .thenReturn(4L);
            Map<String, Object> summary = controller.getTodaySummary(adminAuth);
            assertEquals(todayIst, summary.get("date"));
            assertEquals(4L, summary.get("present"));
            assertEquals(ZoneId.of("Asia/Kolkata"), AttendanceController.ATTENDANCE_ZONE);

            // Ownership delegation passes Authentication cleanly.
            setAuth("student1@example.com", "ROLE_STUDENT");
            when(service.getAttendanceByStudentForPrincipal(10L, studentAuth))
                    .thenReturn(List.of(new AttendanceResponse(
                            1L, 10L, "Student One", todayIst,
                            AttendanceStatus.PRESENT, LocalDateTime.now())));
            assertEquals(1, controller.getAttendanceByStudent(10L, studentAuth).size());
        }
    }

    @Test
    void studentOwnershipCheckBlocksOtherStudentAndUnmappedAccount() {
        AttendanceRepository attendanceRepo = mock(AttendanceRepository.class);
        StudentRepository studentRepo = mock(StudentRepository.class);
        AttendanceService service = new AttendanceService(attendanceRepo, studentRepo);

        Student student1 = new Student();
        student1.setId(10L);
        student1.setEmail("student1@example.com");
        student1.setFullName("Student One");
        student1.setActive(true);

        when(studentRepo.findByEmailIgnoreCase("student1@example.com")).thenReturn(Optional.of(student1));
        when(studentRepo.findById(10L)).thenReturn(Optional.of(student1));
        when(attendanceRepo.findByStudent_IdOrderByDateDesc(10L)).thenReturn(List.of());

        // Own records succeed.
        assertNotNull(service.getAttendanceByStudentForPrincipal(10L, "student1@example.com", true));

        // Another student's ID throws AccessDeniedException without querying student 20.
        assertThrows(
                AccessDeniedException.class,
                () -> service.getAttendanceByStudentForPrincipal(20L, "student1@example.com", true)
        );
        verify(studentRepo, never()).findById(20L);
        verify(attendanceRepo, never()).findByStudent_IdOrderByDateDesc(20L);

        // Unmapped email throws AccessDeniedException.
        when(studentRepo.findByEmailIgnoreCase("unmapped@example.com")).thenReturn(Optional.empty());
        assertThrows(
                AccessDeniedException.class,
                () -> service.getAttendanceByStudentForPrincipal(10L, "unmapped@example.com", true)
        );

        // Privileged role bypasses student-only ownership check.
        assertNotNull(service.getAttendanceByStudentForPrincipal(10L, "admin@example.com", false));
    }

    @Test
    void inactiveStudentCannotReceiveNewAttendance() {
        AttendanceRepository attendanceRepo = mock(AttendanceRepository.class);
        StudentRepository studentRepo = mock(StudentRepository.class);
        AttendanceService service = new AttendanceService(attendanceRepo, studentRepo);

        LocalDate todayIst = LocalDate.now(ZoneId.of("Asia/Kolkata"));

        Student inactive = new Student();
        inactive.setId(5L);
        inactive.setFullName("Inactive Student");
        inactive.setActive(false);

        when(studentRepo.findById(5L)).thenReturn(Optional.of(inactive));
        assertThrows(
                IllegalArgumentException.class,
                () -> service.markAttendance(new AttendanceRequest(5L, todayIst, AttendanceStatus.PRESENT))
        );
        verify(attendanceRepo, never()).save(any(Attendance.class));

        Student active = new Student();
        active.setId(6L);
        active.setFullName("Active Student");
        active.setActive(true);
        when(studentRepo.findById(6L)).thenReturn(Optional.of(active));
        when(attendanceRepo.existsByStudent_IdAndDate(6L, todayIst)).thenReturn(false);
        when(attendanceRepo.save(any(Attendance.class))).thenAnswer(inv -> inv.getArgument(0));

        AttendanceResponse saved = service.markAttendance(
                new AttendanceRequest(6L, todayIst, AttendanceStatus.PRESENT));
        assertEquals(6L, saved.studentId());
        assertEquals(AttendanceStatus.PRESENT, saved.status());
    }

    @Test
    void automaticAbsenceRespectsNotificationsToggleAndClosingTimeBoundary() {
        StudentRepository studentRepo = mock(StudentRepository.class);
        AttendanceRepository attendanceRepo = mock(AttendanceRepository.class);
        AttendanceSettingsService settingsService = mock(AttendanceSettingsService.class);
        EmailService emailService = mock(EmailService.class);

        AutomaticAbsenceService absenceService = new AutomaticAbsenceService(
                studentRepo, attendanceRepo, settingsService, emailService);

        LocalDate sunday = LocalDate.of(2026, 12, 27); // Sunday
        AttendanceSettings settings = new AttendanceSettings();
        settings.setClosingTime(LocalTime.of(17, 15));
        settings.setWorkingDays("SUNDAY,MONDAY");
        settings.setNotificationsEnabled(false);

        Student active = new Student();
        active.setId(1L);
        active.setFullName("Student One");
        active.setEmail("s1@example.com");
        active.setActive(true);

        when(settingsService.getSettings()).thenReturn(settings);
        when(settingsService.isWorkingDay(DayOfWeek.SUNDAY)).thenReturn(true);
        when(studentRepo.findAll()).thenReturn(List.of(active));
        when(attendanceRepo.existsByStudent_IdAndDate(1L, sunday)).thenReturn(false);

        // Before closing time -> nothing marked, no email.
        int before = absenceService.markAbsentStudentsForDate(
                sunday, sunday, LocalTime.of(17, 14, 59));
        assertEquals(0, before);
        verify(attendanceRepo, never()).save(any(Attendance.class));
        verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());

        // At closing time with notifications disabled -> ABSENT recorded, email suppressed.
        int disabledCount = absenceService.markAbsentStudentsForDate(
                sunday, sunday, LocalTime.of(17, 15, 0));
        assertEquals(1, disabledCount);
        verify(attendanceRepo, times(1)).save(any(Attendance.class));
        verify(emailService, never()).sendEmail(anyString(), anyString(), anyString());

        // With notifications enabled -> ABSENT recorded and email sent.
        settings.setNotificationsEnabled(true);
        int enabledCount = absenceService.markAbsentStudentsForDate(
                sunday, sunday, LocalTime.of(17, 20, 0));
        assertEquals(1, enabledCount);
        verify(emailService, times(1)).sendEmail(eq("s1@example.com"), anyString(), anyString());
    }

    @Test
    void schedulerCronRunsAllDaysRespectsWorkingDaysClosingTimeAndIdempotency() throws Exception {
        Method scheduledMethod = AutomaticAbsenceScheduler.class.getMethod("markAbsentStudents");
        Scheduled scheduled = scheduledMethod.getAnnotation(Scheduled.class);
        assertNotNull(scheduled);
        assertEquals("0 * * * * *", scheduled.cron());
        assertEquals("Asia/Kolkata", scheduled.zone());

        AutomaticAbsenceService absenceService = mock(AutomaticAbsenceService.class);
        AttendanceSettingsService settingsService = mock(AttendanceSettingsService.class);
        AbsenceProcessingGuard guard = new AbsenceProcessingGuard();
        AutomaticAbsenceScheduler scheduler = new AutomaticAbsenceScheduler(
                absenceService, settingsService, guard);

        AttendanceSettings settings = new AttendanceSettings();
        settings.setClosingTime(LocalTime.of(17, 15));
        when(settingsService.getSettings()).thenReturn(settings);

        LocalDate sunday = LocalDate.of(2026, 12, 27);

        // Sunday disabled -> skipped.
        when(settingsService.isWorkingDay(DayOfWeek.SUNDAY)).thenReturn(false);
        scheduler.markAbsentStudents(sunday, LocalTime.of(18, 0));
        verify(absenceService, never()).markAbsentStudentsForDate(any());

        // Sunday enabled, before closing time -> skipped.
        when(settingsService.isWorkingDay(DayOfWeek.SUNDAY)).thenReturn(true);
        scheduler.markAbsentStudents(sunday, LocalTime.of(17, 14));
        verify(absenceService, never()).markAbsentStudentsForDate(any());

        // Sunday enabled, after closing time -> runs ONCE across repeated ticks.
        when(absenceService.markAbsentStudentsForDate(sunday)).thenReturn(2);
        scheduler.markAbsentStudents(sunday, LocalTime.of(17, 15));
        scheduler.markAbsentStudents(sunday, LocalTime.of(17, 16));
        verify(absenceService, times(1)).markAbsentStudentsForDate(sunday);
    }

    private Authentication setAuth(String email, String authority) {
        Authentication auth = new UsernamePasswordAuthenticationToken(
                email,
                null,
                List.of(new SimpleGrantedAuthority(authority))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
        return auth;
    }

    @Configuration
    @EnableMethodSecurity
    static class SecurityTestConfig {
        @Bean
        AttendanceService attendanceService() {
            return mock(AttendanceService.class);
        }

        @Bean
        FaceRecognitionClient faceRecognitionClient() {
            return mock(FaceRecognitionClient.class);
        }

        @Bean
        AttendanceSettingsService attendanceSettingsService() {
            AttendanceSettingsService mock = mock(AttendanceSettingsService.class);
            when(mock.getSettings()).thenReturn(new AttendanceSettings());
            return mock;
        }

        @Bean
        AttendanceController attendanceController(
                AttendanceService attendanceService,
                FaceRecognitionClient faceRecognitionClient) {
            return new AttendanceController(attendanceService, faceRecognitionClient);
        }

        @Bean
        AttendanceSettingsController attendanceSettingsController(
                AttendanceSettingsService settingsService) {
            return new AttendanceSettingsController(settingsService);
        }
    }
}
