package com.lifekit.backend.decision.service;

public class DecisionException extends RuntimeException {

    public enum Code { INVALID_INPUT, INVALID_LINK, REQUEST_FORBIDDEN, REQUEST_DECIDED, ACCESS_ENDED }

    private final Code code;

    public DecisionException(Code code) {
        super(code.name());
        this.code = code;
    }

    public Code getCode() {
        return code;
    }
}
