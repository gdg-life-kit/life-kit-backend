package com.lifekit.backend.work.service;

import lombok.Getter;

@Getter
public class WorkException extends RuntimeException {

    public enum Code {
        INVALID_LINK, REQUEST_FORBIDDEN, ACCESS_ENDED, INTERNAL_ERROR
    }

    private final Code code;

    public WorkException(Code code) {
        super(code.name());
        this.code = code;
    }
}
