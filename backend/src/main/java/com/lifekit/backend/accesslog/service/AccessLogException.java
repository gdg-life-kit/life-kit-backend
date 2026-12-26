package com.lifekit.backend.accesslog.service;

public class AccessLogException extends RuntimeException {

    public enum Code {
        INVALID_LINK, REQUEST_FORBIDDEN, ACCESS_ENDED, INTERNAL_ERROR
    }

    private final Code code;

    // 다른 패키지의 열람 처리기도 승인된 오류 코드만 전달하며 원문이나 내부 예외를 노출하지 않는다.
    public AccessLogException(Code code) {
        super(code.name());
        this.code = code;
    }

    public Code getCode() {
        return code;
    }
}
