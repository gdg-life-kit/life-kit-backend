package com.lifekit.backend.tasklink.service;

public class TaskLinkException extends RuntimeException {

    public enum Code {
        INVALID_LINK, ACCESS_ENDED, REQUEST_FORBIDDEN, REQUEST_DECIDED, WORK_COMPLETED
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
