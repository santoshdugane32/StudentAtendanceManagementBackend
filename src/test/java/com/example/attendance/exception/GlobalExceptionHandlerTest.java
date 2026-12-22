package com.example.attendance.exception;

import com.example.attendance.dto.StudentCreateRequest;
import jakarta.validation.Valid;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mail.MailSendException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void validationFailureReturns400WithFieldErrors() throws Exception {
        mockMvc.perform(post("/test/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rollNumber\":\"\",\"fullName\":\"\",\"email\":\"not-an-email\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.path").value("/test/validate"))
                .andExpect(jsonPath("$.validationErrors.rollNumber").exists())
                .andExpect(jsonPath("$.validationErrors.fullName").exists())
                .andExpect(jsonPath("$.validationErrors.email").exists());
    }

    @Test
    void malformedJsonReturnsSafe400WithoutInternalDetails() throws Exception {
        mockMvc.perform(post("/test/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Invalid request body, date, time, or enum value"))
                .andExpect(content().string(not(containsString("JsonParseException"))))
                .andExpect(content().string(not(containsString("com.fasterxml"))))
                .andExpect(content().string(not(containsString("tools.jackson"))));
    }

    @Test
    void typeMismatchReturns400() throws Exception {
        mockMvc.perform(get("/test/date/not-a-date"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Invalid value for parameter 'date'"));
    }

    @Test
    void resourceNotFoundReturns404() throws Exception {
        mockMvc.perform(get("/test/not-found"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("Student not found with id: 99"));
    }

    @Test
    void duplicateAttendanceReturns409PreservingExpectedPhrase() throws Exception {
        mockMvc.perform(get("/test/duplicate-attendance"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value(containsString("Attendance already exists")));
    }

    @Test
    void dataIntegrityViolationMapsConstraintsWithoutLeakingSql() throws Exception {
        mockMvc.perform(get("/test/db-constraint"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("Attendance already exists for this student on this date"))
                .andExpect(content().string(not(containsString("ERROR:"))))
                .andExpect(content().string(not(containsString("duplicate key"))));

        mockMvc.perform(get("/test/db-roll-constraint"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Roll number already exists."))
                .andExpect(content().string(not(containsString("students"))));

        mockMvc.perform(get("/test/db-email-constraint"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("An account or profile with this email already exists."))
                .andExpect(content().string(not(containsString("uk_users_email"))));
    }

    @Test
    void badCredentialsReturns401() throws Exception {
        mockMvc.perform(get("/test/unauthorized"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Invalid email or password"));
    }

    @Test
    void disabledAccountAndAccessDeniedReturn403() throws Exception {
        mockMvc.perform(get("/test/disabled"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message").value("Your account is not activated. Please activate it first."));

        mockMvc.perform(get("/test/forbidden"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message").value("You do not have permission to perform this action"));
    }

    @Test
    void externalServiceAndMailErrorsReturn502And503Safely() throws Exception {
        mockMvc.perform(get("/test/bad-gateway"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.status").value(502));

        mockMvc.perform(get("/test/service-unavailable"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503));

        mockMvc.perform(get("/test/mail-failure"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(content().string(not(containsString("smtp.secret"))));
    }

    @Test
    void unexpectedExceptionReturnsGeneric500WithoutLeakingDetails() throws Exception {
        mockMvc.perform(get("/test/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.message").value("An unexpected server error occurred. Please try again later."))
                .andExpect(content().string(not(containsString("super-secret-password"))));
    }

    @Test
    void invalidArgumentReturns400() throws Exception {
        mockMvc.perform(get("/test/bad-request"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Please upload a face image"));
    }

    @RestController
    @RequestMapping("/test")
    static class TestController {

        @PostMapping("/validate")
        String validate(@Valid @RequestBody StudentCreateRequest request) {
            return "ok";
        }

        @GetMapping("/date/{date}")
        String date(@PathVariable LocalDate date) {
            return date.toString();
        }

        @GetMapping("/not-found")
        String notFound() {
            throw new ResourceNotFoundException("Student not found with id: 99");
        }

        @GetMapping("/duplicate-attendance")
        String duplicateAttendance() {
            throw new DuplicateResourceException(
                    "Attendance already exists for this student on this date");
        }

        @GetMapping("/db-constraint")
        String dbConstraint() {
            throw new DataIntegrityViolationException(
                    "ERROR: duplicate key value violates unique constraint \"uk_attendance_student_date\"");
        }

        @GetMapping("/db-roll-constraint")
        String dbRollConstraint() {
            throw new DataIntegrityViolationException(
                    "ERROR: duplicate key on table students column roll_number");
        }

        @GetMapping("/db-email-constraint")
        String dbEmailConstraint() {
            throw new DataIntegrityViolationException(
                    "ERROR: duplicate key violates unique constraint \"uk_users_email\"");
        }

        @GetMapping("/unauthorized")
        String unauthorized() {
            throw new BadCredentialsException("internal detail should not leak");
        }

        @GetMapping("/disabled")
        String disabled() {
            throw new DisabledException("Your account is not activated. Please activate it first.");
        }

        @GetMapping("/forbidden")
        String forbidden() {
            throw new AccessDeniedException("sensitive role detail");
        }

        @GetMapping("/bad-gateway")
        String badGateway() {
            throw new ExternalServiceException(
                    HttpStatus.BAD_GATEWAY,
                    "Face recognition service failed to process the image. Please try again later.");
        }

        @GetMapping("/service-unavailable")
        String serviceUnavailable() {
            throw new ExternalServiceException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Face recognition service is currently unavailable. Please try again later.");
        }

        @GetMapping("/mail-failure")
        String mailFailure() {
            throw new MailSendException("SMTP auth failed for smtp.secret");
        }

        @GetMapping("/unexpected")
        String unexpected() {
            throw new RuntimeException("SQL leak super-secret-password");
        }

        @GetMapping("/bad-request")
        String badRequest() {
            throw new IllegalArgumentException("Please upload a face image");
        }
    }
}
