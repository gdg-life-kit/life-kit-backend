package com.lifekit.backend.handover.list.service;

import lombok.Getter;

@Getter
public class HandoverListException extends RuntimeException {

    public enum Code { AUTH_REQUIRED, INTERNAL_ERROR }
    private final Code code;

    public HandoverListException(Code code) {
        super(code.name());
        this.code = code;
    }
}
