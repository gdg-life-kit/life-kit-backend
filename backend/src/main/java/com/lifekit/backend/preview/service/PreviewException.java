package com.lifekit.backend.preview.service;

import lombok.Getter;

@Getter
public class PreviewException extends RuntimeException {

    public enum Code {
        INVALID_LINK, REQUEST_FORBIDDEN, ACCESS_ENDED, TOO_MANY_REQUESTS, INTERNAL_ERROR
    }

    private final Code code;

    public PreviewException(Code code) {
        super(code.name());
        this.code = code;
    }
}
