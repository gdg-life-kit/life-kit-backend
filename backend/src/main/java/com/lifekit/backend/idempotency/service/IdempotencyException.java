package com.lifekit.backend.idempotency.service;

public class IdempotencyException extends RuntimeException {

    public enum Code { INVALID_INPUT, IDEMPOTENCY_KEY_REUSED }

    private final Code code;

    IdempotencyException(Code code) {
        super(code.name());
        this.code = code;
    }

    public Code getCode() {
        return code;
    }
}
