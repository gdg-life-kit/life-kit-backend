package com.lifekit.backend.progress.service;

public class ProgressException extends RuntimeException {

    public enum Code {
        INVALID_INPUT, INVALID_LINK, REQUEST_FORBIDDEN, ACCESS_ENDED, WORK_COMPLETED, IDEMPOTENCY_KEY_REUSED, TOO_MANY_REQUESTS
    }

    private final Code code;

    public ProgressException(Code code) {
        super(code.name());
        this.code = code;
    }

    public Code getCode() {
        return code;
    }
}
