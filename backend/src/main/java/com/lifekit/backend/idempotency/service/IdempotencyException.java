package com.lifekit.backend.idempotency.service;

public class IdempotencyException extends RuntimeException {

    public enum Code { INVALID_INPUT, IDEMPOTENCY_KEY_REUSED, TASK_NOT_ALLOWED, FORBIDDEN, ACCESS_ENDED, REQUEST_FORBIDDEN, WORK_COMPLETED }

    private final Code code;

    IdempotencyException(Code code) {
        super(code.name());
        this.code = code;
    }

    public Code getCode() {
        return code;
    }
}
