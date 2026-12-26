package com.lifekit.backend.auth.service;

public class AuthException extends RuntimeException {

    private final int status;
    private final Long retryAfterSeconds;
    private final String code;

    public AuthException(int status,
                         String code,
                         String message) {
        this(status, code, message, null);
    }

    public AuthException(int status, String code, String message, Long retryAfterSeconds) {
        super(message);
        this.retryAfterSeconds = retryAfterSeconds;
        this.status = status;
        this.code = code;
    }

    public int getStatus() {
        return status;
    }

    public Long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }

    public String getCode() {
        return code;
    }
}
