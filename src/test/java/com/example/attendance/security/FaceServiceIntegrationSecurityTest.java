package com.example.attendance.security;

import com.example.attendance.controller.AttendanceController;
import com.example.attendance.controller.StudentController;
import com.example.attendance.dto.AttendanceRequest;
import com.example.attendance.dto.AttendanceResponse;
import com.example.attendance.entity.AttendanceStatus;
import com.example.attendance.entity.Student;
import com.example.attendance.exception.DuplicateResourceException;
import com.example.attendance.exception.ExternalServiceException;
import com.example.attendance.exception.ResourceNotFoundException;
import com.example.attendance.service.AttendanceService;
import com.example.attendance.service.EmailOtpService;
import com.example.attendance.service.FaceRecognitionClient;
import com.example.attendance.service.StudentService;
import com.example.attendance.service.TeacherScopeService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FaceServiceIntegrationSecurityTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void studentFaceRegistrationAllowsAdminOnlyAndPreservesResponse() {
        try (AnnotationConfigApplicationContext ctx =
                     new AnnotationConfigApplicationContext(TestMethodSecurityConfig.class)) {

            StudentController controller = ctx.getBean(StudentController.class);
            StudentService studentService = ctx.getBean(StudentService.class);
            FaceRecognitionClient faceClient = ctx.getBean(FaceRecognitionClient.class);

            MockMultipartFile validImage = new MockMultipartFile(
                    "file", "face.jpg", "image/jpeg", new byte[]{1, 2, 3, 4});

            setRole("ROLE_STUDENT");
            assertThrows(AccessDeniedException.class, () -> controller.registerStudentFace(1L, validImage));

            setRole("ROLE_TEACHER");
            assertThrows(AccessDeniedException.class, () -> controller.registerStudentFace(1L, validImage));

            verify(faceClient, never()).registerFace(anyLong(), any(), anyString(), anyString());

            setRole("ROLE_ADMIN");
            Student existing = new Student();
            existing.setId(5L);
            when(studentService.getStudentById(5L)).thenReturn(existing);
            when(faceClient.registerFace(eq(5L), any(), eq("face.jpg"), eq("image/jpeg")))
                    .thenReturn(Map.of(
                            "success", true,
                            "student_id", 5,
                            "embedding_dimensions", 512,
                            "message", "Face registered successfully in PostgreSQL"
                    ));

            Map<String, Object> result = controller.registerStudentFace(5L, validImage);
            assertEquals(true, result.get("success"));
            assertEquals(5, result.get("student_id"));
            assertEquals(512, result.get("embedding_dimensions"));

            MockMultipartFile badFile = new MockMultipartFile(
                    "file", "doc.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
            assertThrows(IllegalArgumentException.class, () -> controller.registerStudentFace(5L, badFile));
            assertThrows(IllegalArgumentException.class, () -> controller.registerStudentFace(0L, validImage));

            when(studentService.getStudentById(999L))
                    .thenThrow(new ResourceNotFoundException("Student not found with id: 999"));
            assertThrows(ResourceNotFoundException.class, () -> controller.registerStudentFace(999L, validImage));
        }
    }

    @Test
    void faceAttendanceAllowsAdminAndTeacherBlocksStudentAndPreservesConflict() {
        try (AnnotationConfigApplicationContext ctx =
                     new AnnotationConfigApplicationContext(TestMethodSecurityConfig.class)) {

            AttendanceController controller = ctx.getBean(AttendanceController.class);
            AttendanceService attendanceService = ctx.getBean(AttendanceService.class);
            FaceRecognitionClient faceClient = ctx.getBean(FaceRecognitionClient.class);

            MockMultipartFile validImage = new MockMultipartFile(
                    "file", "scan.jpg", "image/jpeg", new byte[]{1, 2, 3});

            setRole("ROLE_STUDENT");
            assertThrows(AccessDeniedException.class, () -> controller.markAttendanceByFace(validImage, null));
            verify(faceClient, never()).recognizeFace(any(), anyString(), anyString());

            when(faceClient.recognizeFace(any(), eq("scan.jpg"), eq("image/jpeg")))
                    .thenReturn(Map.of("recognized", true, "student_id", 7, "similarity", 0.82));
            when(attendanceService.markAttendanceForPrincipal(any(AttendanceRequest.class), any()))
                    .thenReturn(new AttendanceResponse(
                            11L, 7L, "Test Student", LocalDate.now(),
                            AttendanceStatus.PRESENT, LocalDateTime.now()));

            setRole("ROLE_TEACHER");
            AttendanceResponse teacherRes = controller.markAttendanceByFace(validImage, null);
            assertEquals(7L, teacherRes.studentId());

            setRole("ROLE_ADMIN");
            AttendanceResponse adminRes = controller.markAttendanceByFace(validImage, null);
            assertEquals(AttendanceStatus.PRESENT, adminRes.status());

            // Duplicate attendance conflict preserves expected phrase.
            when(attendanceService.markAttendanceForPrincipal(any(AttendanceRequest.class), any()))
                    .thenThrow(new DuplicateResourceException(
                            "Attendance already exists for this student on this date"));
            DuplicateResourceException dup = assertThrows(
                    DuplicateResourceException.class,
                    () -> controller.markAttendanceByFace(validImage, null)
            );
            assertTrue(dup.getMessage().contains("Attendance already exists"));

            // Unrecognized face -> 400
            when(faceClient.recognizeFace(any(), anyString(), anyString()))
                    .thenReturn(Map.of("recognized", false, "message", "No matching student found"));
            assertThrows(IllegalArgumentException.class, () -> controller.markAttendanceByFace(validImage, null));

            // Malformed student_id from upstream -> 502
            when(faceClient.recognizeFace(any(), anyString(), anyString()))
                    .thenReturn(Map.of("recognized", true, "student_id", "bad-id"));
            ExternalServiceException badUpstream = assertThrows(
                    ExternalServiceException.class,
                    () -> controller.markAttendanceByFace(validImage, null)
            );
            assertEquals(502, badUpstream.getStatus().value());
        }
    }

    @Test
    void faceRecognitionClientFailsClosedAndSendsServiceKeyWithoutLeaking() throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        // Fail closed when API key is missing.
        FaceRecognitionClient unconfigured = new FaceRecognitionClient(
                "http://127.0.0.1:9", "", 1000, 1000, mapper);
        ExternalServiceException unconfiguredErr = assertThrows(
                ExternalServiceException.class,
                () -> unconfigured.recognizeFace(new byte[]{1, 2}, "a.jpg", "image/jpeg")
        );
        assertEquals(503, unconfiguredErr.getStatus().value());

        String secret = "super-secret-service-key-value-9876543210";
        AtomicReference<String> receivedHeader = new AtomicReference<>();
        AtomicReference<String> receivedBody = new AtomicReference<>();
        AtomicReference<Integer> nextStatus = new AtomicReference<>(200);
        AtomicReference<String> nextResponse = new AtomicReference<>(
                "{\"success\":true,\"student_id\":5,\"embedding_dimensions\":512,\"message\":\"ok\"}"
        );

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            receivedHeader.set(exchange.getRequestHeaders().getFirst("X-Service-Key"));
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] respBytes = nextResponse.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(nextStatus.get(), respBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(respBytes);
            }
        });
        server.start();

        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            FaceRecognitionClient client = new FaceRecognitionClient(baseUrl, secret, 2000, 2000, mapper);

            // Successful registration request includes X-Service-Key and student_id + file parts
            Map<String, Object> reg = client.registerFace(5L, new byte[]{1, 2, 3}, "face.jpg", "image/jpeg");
            assertEquals(true, reg.get("success"));
            assertEquals(secret, receivedHeader.get());
            assertTrue(receivedBody.get().contains("name=\"student_id\""));
            assertTrue(receivedBody.get().contains("name=\"file\""));

            // Upstream 400 -> IllegalArgumentException with normalized user-friendly message
            nextStatus.set(400);
            nextResponse.set("{\"detail\":\"No face detected. Upload a clear face image.\"}");
            IllegalArgumentException err400 = assertThrows(
                    IllegalArgumentException.class,
                    () -> client.recognizeFace(new byte[]{1}, "f.jpg", "image/jpeg")
            );
            assertEquals("No face detected. Please position your face clearly in front of the camera.", err400.getMessage());

            nextStatus.set(400);
            nextResponse.set("{\"detail\":\"Multiple faces detected. Upload an image with one face.\"}");
            IllegalArgumentException errMulti = assertThrows(
                    IllegalArgumentException.class,
                    () -> client.recognizeFace(new byte[]{1}, "f.jpg", "image/jpeg")
            );
            assertEquals("Multiple faces detected. Please ensure only one person is visible.", errMulti.getMessage());

            // Upstream 404 -> ResourceNotFoundException
            nextStatus.set(404);
            nextResponse.set("{\"detail\":\"Student ID does not exist\"}");
            assertThrows(
                    ResourceNotFoundException.class,
                    () -> client.registerFace(99L, new byte[]{1}, "f.jpg", "image/jpeg")
            );

            // Upstream 409 -> DuplicateResourceException with exact safe message
            nextStatus.set(409);
            nextResponse.set("{\"detail\":\"This face is already registered. Please use the existing student record.\"}");
            DuplicateResourceException dupFace = assertThrows(
                    DuplicateResourceException.class,
                    () -> client.registerFace(5L, new byte[]{1}, "f.jpg", "image/jpeg")
            );
            assertEquals(
                    "This face is already registered. Please use the existing student record.",
                    dupFace.getMessage()
            );

            // Upstream 401 -> 502 Bad Gateway, secret never leaked
            nextStatus.set(401);
            nextResponse.set("{\"detail\":\"Invalid credentials " + secret + "\"}");
            ExternalServiceException err401 = assertThrows(
                    ExternalServiceException.class,
                    () -> client.recognizeFace(new byte[]{1}, "f.jpg", "image/jpeg")
            );
            assertEquals(502, err401.getStatus().value());
            assertFalse(err401.getMessage().contains(secret));
        } finally {
            server.stop(0);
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
    static class TestMethodSecurityConfig {
        @Bean
        StudentService studentService() {
            return mock(StudentService.class);
        }

        @Bean
        EmailOtpService emailOtpService() {
            return mock(EmailOtpService.class);
        }

        @Bean
        AttendanceService attendanceService() {
            return mock(AttendanceService.class);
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

        @Bean
        AttendanceController attendanceController(
                AttendanceService attendanceService,
                FaceRecognitionClient faceRecognitionClient) {
            return new AttendanceController(attendanceService, faceRecognitionClient);
        }
    }
}
