package com.example.attendance.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiErrorResponse(
        Instant timestamp,
        int status,
        String code,
        String error,
        String message,
        String path,
        List<FieldErrorDetail> fieldErrors,
        Map<String, String> validationErrors
) {
    public record FieldErrorDetail(String field, String message) {}

    public ApiErrorResponse(
            int status,
            String code,
            String error,
            String message,
            String path) {
        this(Instant.now(), status, code, error, message, path, null, null);
    }

    public ApiErrorResponse(
            int status,
            String code,
            String error,
            String message,
            String path,
            Map<String, String> validationErrors) {
        this(
                Instant.now(),
                status,
                code,
                error,
                message,
                path,
                (validationErrors == null || validationErrors.isEmpty())
                        ? null
                        : validationErrors.entrySet().stream()
                                .map(e -> new FieldErrorDetail(e.getKey(), e.getValue()))
                                .toList(),
                (validationErrors == null || validationErrors.isEmpty())
                        ? null
                        : validationErrors
        );
    }
}
