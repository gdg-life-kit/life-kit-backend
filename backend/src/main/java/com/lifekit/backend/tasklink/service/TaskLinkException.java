package com.lifekit.backend.tasklink.service;

public class TaskLinkException extends RuntimeException {

    public enum Code {
        INVALID_LINK, ACCESS_ENDED
    }

    private final Code code;

    TaskLinkException(Code code) {
        super(code.name());
        this.code = code;
    }

    public Code getCode() {
        return code;
    }
}
