package com.example.attendance.exception;

import org.springframework.http.HttpStatus;

public class ExternalServiceException extends RuntimeException {

    private final HttpStatus status;

    public ExternalServiceException(String message) {
        this(HttpStatus.BAD_GATEWAY, message, null);
    }

    public ExternalServiceException(HttpStatus status, String message) {
        this(status, message, null);
    }

    public ExternalServiceException(
            HttpStatus status,
            String message,
            Throwable cause) {
        super(message, cause);
        this.status = status == null ? HttpStatus.BAD_GATEWAY : status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
