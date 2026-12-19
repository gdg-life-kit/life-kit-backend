package com.lifekit.backend.accesslog.service;

public class AccessLogException extends RuntimeException {

    public enum Code {
        INVALID_LINK, REQUEST_FORBIDDEN, ACCESS_ENDED, INTERNAL_ERROR
    }

    private final Code code;

    AccessLogException(Code code) {
        super(code.name());
        this.code = code;
    }

    public Code getCode() {
        return code;
    }
}
