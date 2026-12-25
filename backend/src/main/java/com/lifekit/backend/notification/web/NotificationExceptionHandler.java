package com.lifekit.backend.notification.web;

import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = NotificationController.class)
public class NotificationExceptionHandler {

    record ApiError(String code, String message, String traceId) {}

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ApiError> unauthorized() {
        return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED", "로그인 정보가 유효하지 않습니다.");
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> forbidden() {
        return error(HttpStatus.FORBIDDEN, "FORBIDDEN", "허용되지 않은 작업입니다.");
    }

    @ExceptionHandler(NotificationController.InvalidNotificationId.class)
    ResponseEntity<ApiError> invalid() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "요청의 경로 또는 헤더를 확인해 주세요.");
    }

    @ExceptionHandler({NotificationController.InvalidSettings.class, HttpMessageNotReadableException.class})
    ResponseEntity<ApiError> invalidSettings() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "두 알림 설정을 모두 참 또는 거짓으로 입력해 주세요.");
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<ApiError> missing() {
        // 다른 회원의 알림인지 존재하지 않는 알림인지 구별할 수 없도록 한다.
        return error(HttpStatus.NOT_FOUND, "NOT_FOUND", "대상을 찾을 수 없습니다.");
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
