package com.lifekit.backend.handover.allowed.service;

import lombok.Getter;

@Getter
public class AllowedTaskException extends RuntimeException {

    public enum Code { INVALID_INPUT, AUTH_REQUIRED, FORBIDDEN, NOT_FOUND, INTERNAL_ERROR }
    private final Code code;

    public AllowedTaskException(Code code) {
        super(code.name());
        this.code = code;
    }
}
