package com.lifekit.backend.handover.detail.web;

import com.lifekit.backend.handover.detail.service.HandoverDetailException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = HandoverDetailController.class)
public class HandoverDetailExceptionHandler {

    record ApiError(String code, String message, String traceId) {}

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ApiError> unauthorized() {
        return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED", "로그인 정보가 유효하지 않습니다.");
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> forbidden() {
        return error(HttpStatus.FORBIDDEN, "FORBIDDEN", "허용되지 않은 작업입니다.");
    }

    @ExceptionHandler(HandoverDetailException.class)
    ResponseEntity<ApiError> detailError(HandoverDetailException exception) {
        return switch (exception.getCode()) {
            case INVALID_INPUT -> error(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "요청의 경로 또는 헤더를 확인해 주세요.");
            case FORBIDDEN -> forbidden();
            case NOT_FOUND -> error(HttpStatus.NOT_FOUND, "NOT_FOUND", "대상을 찾을 수 없습니다.");
            case AUTH_REQUIRED -> unauthorized();
            case INTERNAL_ERROR -> internal();
        };
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> internal() {
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "요청을 처리하지 못했습니다.");
    }

    private ResponseEntity<ApiError> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new ApiError(code, message, UUID.randomUUID().toString()));
    }
}
