package com.lifekit.backend.handover.end.service;

import lombok.Getter;

@Getter
public class HandoverEndException extends RuntimeException {

    public enum Code {
        INVALID_INPUT, AUTH_REQUIRED, FORBIDDEN, NOT_FOUND,
        HANDOVER_ENDED, IDEMPOTENCY_KEY_REUSED, INTERNAL_ERROR
    }

    private final Code code;

    public HandoverEndException(Code code) {
        super(code.name());
        this.code = code;
    }
}
