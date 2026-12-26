package com.lifekit.backend.handover.start.service;

import lombok.Getter;

@Getter
public class StartException extends RuntimeException {

    public enum Code {
        INVALID_INPUT, AUTH_REQUIRED, TASK_NOT_ALLOWED, NOT_FOUND, SETTINGS_CHANGED, HANDOVER_ACTIVE,
        SHARE_DATE_PASSED, IDEMPOTENCY_KEY_REUSED, TOO_MANY_REQUESTS, INTERNAL_ERROR
    }

    private final Code code;

    public StartException(Code code) {
        super(code.name());
        this.code = code;
    }
}
