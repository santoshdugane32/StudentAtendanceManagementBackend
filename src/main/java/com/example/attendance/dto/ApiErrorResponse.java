package com.example.attendance.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiErrorResponse(
        Instant timestamp,
        int status,
        String error,
        String message,
        String path,
        Map<String, String> validationErrors
) {
    public ApiErrorResponse(
            int status,
            String error,
            String message,
            String path) {
        this(Instant.now(), status, error, message, path, null);
    }

    public ApiErrorResponse(
            int status,
            String error,
            String message,
            String path,
            Map<String, String> validationErrors) {
        this(
                Instant.now(),
                status,
                error,
                message,
                path,
                (validationErrors == null || validationErrors.isEmpty())
                        ? null
                        : validationErrors
        );
    }
}
