package com.lifekit.backend.handover.detail.service;

import lombok.Getter;

@Getter
public class HandoverDetailException extends RuntimeException {

    public enum Code { INVALID_INPUT, AUTH_REQUIRED, FORBIDDEN, NOT_FOUND, INTERNAL_ERROR }
    private final Code code;

    public HandoverDetailException(Code code) {
        super(code.name());
        this.code = code;
    }
}
