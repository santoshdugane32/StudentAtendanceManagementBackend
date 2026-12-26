package com.example.attendance.exception;

import com.example.attendance.dto.ApiErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mail.MailException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleValidation(
            MethodArgumentNotValidException ex,
            HttpServletRequest request) {

        Map<String, String> validationErrors = new LinkedHashMap<>();

        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            String message = safeMessage(
                    fieldError.getDefaultMessage(),
                    "Invalid value"
            );
            validationErrors.putIfAbsent(fieldError.getField(), message);
        }

        ex.getBindingResult().getGlobalErrors().forEach(globalError ->
                validationErrors.putIfAbsent(
                        globalError.getObjectName(),
                        safeMessage(globalError.getDefaultMessage(), "Invalid request")
                )
        );

        String summary = validationErrors.isEmpty()
                ? "Please check the highlighted fields and try again."
                : "Validation failed for: " + String.join(", ", validationErrors.keySet());

        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                summary,
                request,
                validationErrors
        );
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleConstraintViolation(
            ConstraintViolationException ex,
            HttpServletRequest request) {

        Map<String, String> validationErrors = new LinkedHashMap<>();

        for (ConstraintViolation<?> violation : ex.getConstraintViolations()) {
            String propertyPath = violation.getPropertyPath() == null
                    ? "request"
                    : violation.getPropertyPath().toString();
            int lastDot = propertyPath.lastIndexOf('.');
            String field = lastDot >= 0
                    ? propertyPath.substring(lastDot + 1)
                    : propertyPath;

            validationErrors.putIfAbsent(
                    field,
                    safeMessage(violation.getMessage(), "Invalid value")
            );
        }

        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Please check the highlighted fields and try again.",
                request,
                validationErrors
        );
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ApiErrorResponse> handleHandlerMethodValidation(
            HandlerMethodValidationException ex,
            HttpServletRequest request) {

        Map<String, String> validationErrors = new LinkedHashMap<>();

        for (ParameterValidationResult result : ex.getParameterValidationResults()) {
            String paramName = result.getMethodParameter() != null
                    && result.getMethodParameter().getParameterName() != null
                    ? result.getMethodParameter().getParameterName()
                    : "request";
            Integer index = result.getContainerIndex();

            for (MessageSourceResolvable error : result.getResolvableErrors()) {
                String message = safeMessage(error.getDefaultMessage(), "Invalid value");
                String field;
                if (error instanceof FieldError fieldError) {
                    field = index != null
                            ? paramName + "[" + index + "]." + fieldError.getField()
                            : fieldError.getField();
                } else {
                    field = index != null ? paramName + "[" + index + "]" : paramName;
                }
                validationErrors.putIfAbsent(field, message);
            }
        }

        String summary = validationErrors.isEmpty()
                ? "Please check the highlighted fields and try again."
                : "Validation failed for: " + String.join(", ", validationErrors.keySet());

        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                summary,
                request,
                validationErrors
        );
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiErrorResponse> handleInvalidBody(
            HttpMessageNotReadableException ex,
            HttpServletRequest request) {

        log.warn("Unreadable request body at {}", request.getRequestURI());

        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "INVALID_JSON",
                "Invalid request body, date, time, or enum value",
                request,
                null
        );
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiErrorResponse> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex,
            HttpServletRequest request) {

        String paramName = ex.getName() == null ? "parameter" : ex.getName();

        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "INVALID_PARAMETER",
                "Invalid value for parameter '" + paramName + "'",
                request,
                null
        );
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiErrorResponse> handleMissingParameter(
            MissingServletRequestParameterException ex,
            HttpServletRequest request) {

        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "MISSING_PARAMETER",
                "Missing required parameter: " + ex.getParameterName(),
                request,
                null
        );
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiErrorResponse> handleMissingPart(
            MissingServletRequestPartException ex,
            HttpServletRequest request) {

        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "MISSING_FILE",
                "Missing required file or form part: " + ex.getRequestPartName(),
                request,
                null
        );
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiErrorResponse> handleMaxUploadSize(
            MaxUploadSizeExceededException ex,
            HttpServletRequest request) {

        return buildResponse(
                HttpStatus.CONTENT_TOO_LARGE,
                "FILE_TOO_LARGE",
                "Uploaded file exceeds the maximum allowed size",
                request,
                null
        );
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> handleMethodNotSupported(
            HttpRequestMethodNotSupportedException ex,
            HttpServletRequest request) {

        return buildResponse(
                HttpStatus.METHOD_NOT_ALLOWED,
                "METHOD_NOT_ALLOWED",
                "HTTP method not supported for this endpoint",
                request,
                null
        );
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> handleMediaTypeNotSupported(
            HttpMediaTypeNotSupportedException ex,
            HttpServletRequest request) {

        return buildResponse(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "UNSUPPORTED_MEDIA_TYPE",
                "Unsupported content type",
                request,
                null
        );
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleNoResourceFound(
            NoResourceFoundException ex,
            HttpServletRequest request) {

        return buildResponse(
                HttpStatus.NOT_FOUND,
                "RESOURCE_NOT_FOUND",
                "Resource not found",
                request,
                null
        );
    }

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleResourceNotFound(
            ResourceNotFoundException ex,
            HttpServletRequest request) {

        return buildResponse(
                HttpStatus.NOT_FOUND,
                "RESOURCE_NOT_FOUND",
                safeMessage(ex.getMessage(), "Requested resource was not found"),
                request,
                null
        );
    }

    @ExceptionHandler(DuplicateResourceException.class)
    public ResponseEntity<ApiErrorResponse> handleDuplicateResource(
            DuplicateResourceException ex,
            HttpServletRequest request) {

        String message = safeMessage(ex.getMessage(), "A conflicting record already exists");
        String code = deriveDuplicateCode(message);

        return buildResponse(
                HttpStatus.CONFLICT,
                code,
                message,
                request,
                null
        );
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleConflict(
            DataIntegrityViolationException ex,
            HttpServletRequest request) {

        String details = rootCauseDetails(ex);

        if (isCheckConstraintViolation(details)) {
            log.error("Database check constraint violation at {}", request.getRequestURI());

            String message = details.contains("users_role_check")
                    ? "User role configuration error. Please contact your administrator."
                    : "A database constraint error occurred. Please contact your administrator.";

            return buildResponse(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "DATABASE_CONSTRAINT_ERROR",
                    message,
                    request,
                    null
            );
        }

        log.warn("Data integrity violation at {}", request.getRequestURI());

        String message = resolveConflictMessage(details);
        String code = deriveDuplicateCode(message);

        return buildResponse(
                HttpStatus.CONFLICT,
                code,
                message,
                request,
                null
        );
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiErrorResponse> handleBadRequest(
            IllegalArgumentException ex,
            HttpServletRequest request) {

        String message = safeMessage(ex.getMessage(), "Invalid request");
        String code = deriveBadRequestCode(message);

        return buildResponse(
                HttpStatus.BAD_REQUEST,
                code,
                message,
                request,
                null
        );
    }

    @ExceptionHandler(TooManyRequestsException.class)
    public ResponseEntity<ApiErrorResponse> handleTooManyRequests(
            TooManyRequestsException ex,
            HttpServletRequest request) {

        return buildResponse(
                HttpStatus.TOO_MANY_REQUESTS,
                "RATE_LIMITED",
                safeMessage(ex.getMessage(), "Too many requests. Please try again later."),
                request,
                null
        );
    }

    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<ApiErrorResponse> handleBadCredentials(
            BadCredentialsException ex,
            HttpServletRequest request) {

        return buildResponse(
                HttpStatus.UNAUTHORIZED,
                "INVALID_CREDENTIALS",
                "Invalid email or password",
                request,
                null
        );
    }

    @ExceptionHandler(DisabledException.class)
    public ResponseEntity<ApiErrorResponse> handleDisabled(
            DisabledException ex,
            HttpServletRequest request) {

        return buildResponse(
                HttpStatus.FORBIDDEN,
                "ACCOUNT_NOT_ACTIVATED",
                safeMessage(
                        ex.getMessage(),
                        "Your account is not activated. Please activate it first."
                ),
                request,
                null
        );
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiErrorResponse> handleAuthentication(
            AuthenticationException ex,
            HttpServletRequest request) {

        return buildResponse(
                HttpStatus.UNAUTHORIZED,
                "SESSION_EXPIRED",
                "Your session has expired. Please log in again.",
                request,
                null
        );
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiErrorResponse> handleAccessDenied(
            AccessDeniedException ex,
            HttpServletRequest request) {

        return buildResponse(
                HttpStatus.FORBIDDEN,
                "FORBIDDEN",
                "You don't have permission to perform this action.",
                request,
                null
        );
    }

    @ExceptionHandler(MailException.class)
    public ResponseEntity<ApiErrorResponse> handleMailException(
            MailException ex,
            HttpServletRequest request) {

        log.error(
                "Email service failure at {}: {}",
                request.getRequestURI(),
                ex.getClass().getSimpleName()
        );

        return buildResponse(
                HttpStatus.SERVICE_UNAVAILABLE,
                "EMAIL_SERVICE_UNAVAILABLE",
                "Email service is temporarily unavailable. Please try again later.",
                request,
                null
        );
    }

    @ExceptionHandler(ExternalServiceException.class)
    public ResponseEntity<ApiErrorResponse> handleExternalService(
            ExternalServiceException ex,
            HttpServletRequest request) {

        HttpStatus status = ex.getStatus();
        log.error(
                "External service error ({}, {}) at {}",
                status.value(),
                ex.getCode(),
                request.getRequestURI()
        );

        return buildResponse(
                status,
                ex.getCode(),
                safeMessage(
                        ex.getMessage(),
                        "An external service failed to process the request"
                ),
                request,
                null
        );
    }

    @ExceptionHandler(ResourceAccessException.class)
    public ResponseEntity<ApiErrorResponse> handleResourceAccess(
            ResourceAccessException ex,
            HttpServletRequest request) {

        boolean timedOut = isTimeoutCause(ex);
        log.error(
                "External service {} at {}: {}",
                timedOut ? "timed out" : "unreachable",
                request.getRequestURI(),
                ex.getClass().getSimpleName()
        );

        if (timedOut) {
            return buildResponse(
                    HttpStatus.GATEWAY_TIMEOUT,
                    "SERVICE_TIMEOUT",
                    "The external service timed out. Please try again.",
                    request,
                    null
            );
        }

        return buildResponse(
                HttpStatus.SERVICE_UNAVAILABLE,
                "SERVICE_UNAVAILABLE",
                "External service is temporarily unavailable. Please try again later.",
                request,
                null
        );
    }

    @ExceptionHandler(RestClientResponseException.class)
    public ResponseEntity<ApiErrorResponse> handleRestClientResponse(
            RestClientResponseException ex,
            HttpServletRequest request) {

        log.error(
                "External service returned HTTP {} at {}",
                ex.getStatusCode().value(),
                request.getRequestURI()
        );

        return buildResponse(
                HttpStatus.BAD_GATEWAY,
                "BAD_GATEWAY",
                "External service returned an error. Please try again later.",
                request,
                null
        );
    }

    @ExceptionHandler(RestClientException.class)
    public ResponseEntity<ApiErrorResponse> handleRestClient(
            RestClientException ex,
            HttpServletRequest request) {

        log.error(
                "External service client failure at {}: {}",
                request.getRequestURI(),
                ex.getClass().getSimpleName()
        );

        return buildResponse(
                HttpStatus.BAD_GATEWAY,
                "BAD_GATEWAY",
                "Unable to communicate with external service. Please try again later.",
                request,
                null
        );
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpected(
            Exception ex,
            HttpServletRequest request) {

        log.error(
                "Unexpected server error at {}: {}",
                request.getRequestURI(),
                ex.getClass().getSimpleName()
        );

        return buildResponse(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "Something went wrong. Please try again later.",
                request,
                null
        );
    }

    private ResponseEntity<ApiErrorResponse> buildResponse(
            HttpStatus status,
            String code,
            String message,
            HttpServletRequest request,
            Map<String, String> validationErrors) {

        String path = request == null ? null : request.getRequestURI();

        ApiErrorResponse body = new ApiErrorResponse(
                status.value(),
                code,
                status.getReasonPhrase(),
                message,
                path,
                validationErrors
        );

        return ResponseEntity.status(status).body(body);
    }

    private String rootCauseDetails(DataIntegrityViolationException ex) {
        Throwable root = ex.getMostSpecificCause();
        return root == null || root.getMessage() == null
                ? ""
                : root.getMessage().toLowerCase(Locale.ROOT);
    }

    private boolean isCheckConstraintViolation(String details) {
        return details.contains("violates check constraint")
                || details.contains("users_role_check");
    }

    private boolean isTimeoutCause(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof SocketTimeoutException
                    || current instanceof HttpTimeoutException) {
                return true;
            }
            String msg = current.getMessage();
            if (msg != null && msg.toLowerCase(Locale.ROOT).contains("timed out")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private String resolveConflictMessage(String details) {
        if (details.contains("uk_attendance_student_date")) {
            return "Attendance already exists for this student on this date";
        }

        if (details.contains("roll_number")) {
            return "Roll number already exists.";
        }

        if (details.contains("uk_users_email") || details.contains("email")) {
            return "An account or profile with this email already exists.";
        }

        return "A conflicting record already exists";
    }

    private String deriveDuplicateCode(String message) {
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("this face is already registered")
                || lower.contains("face is already registered")) {
            return "DUPLICATE_FACE";
        }
        if (lower.contains("attendance already exists")) {
            return "ATTENDANCE_ALREADY_EXISTS";
        }
        if (lower.contains("roll number")) {
            return "DUPLICATE_ROLL_NUMBER";
        }
        if (lower.contains("email")) {
            return "DUPLICATE_EMAIL";
        }
        return "CONFLICT";
    }

    private String deriveBadRequestCode(String message) {
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("no face detected")) {
            return "NO_FACE_DETECTED";
        }
        if (lower.contains("multiple faces detected")) {
            return "MULTIPLE_FACES_DETECTED";
        }
        if (lower.contains("face not recognized") || lower.contains("could not be recognized")) {
            return "FACE_NOT_RECOGNIZED";
        }
        if (lower.contains("otp")) {
            return "INVALID_OTP";
        }
        if (lower.contains("activation link")) {
            return "INVALID_ACTIVATION_TOKEN";
        }
        if (lower.contains("image") || lower.contains("unsupported image")) {
            return "INVALID_IMAGE";
        }
        if (lower.contains("exceeds the maximum allowed size") || lower.contains("too large")) {
            return "FILE_TOO_LARGE";
        }
        return "INVALID_REQUEST";
    }

    private String safeMessage(String message, String fallback) {
        return (message == null || message.isBlank()) ? fallback : message;
    }
}
