package com.example.attendance.exception;

import org.springframework.http.HttpStatus;

public class ExternalServiceException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public ExternalServiceException(String message) {
        this(HttpStatus.BAD_GATEWAY, null, message, null);
    }

    public ExternalServiceException(HttpStatus status, String message) {
        this(status, null, message, null);
    }

    public ExternalServiceException(
            HttpStatus status,
            String message,
            Throwable cause) {
        this(status, null, message, cause);
    }

    public ExternalServiceException(
            HttpStatus status,
            String code,
            String message,
            Throwable cause) {
        super(message, cause);
        this.status = status == null ? HttpStatus.BAD_GATEWAY : status;
        if (code != null && !code.isBlank()) {
            this.code = code;
        } else if (this.status == HttpStatus.GATEWAY_TIMEOUT) {
            this.code = "SERVICE_TIMEOUT";
        } else if (this.status == HttpStatus.SERVICE_UNAVAILABLE) {
            this.code = "SERVICE_UNAVAILABLE";
        } else {
            this.code = "BAD_GATEWAY";
        }
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
