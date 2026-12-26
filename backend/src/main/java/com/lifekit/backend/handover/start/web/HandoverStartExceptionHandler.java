package com.lifekit.backend.handover.start.web;

import com.lifekit.backend.handover.start.service.StartException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = HandoverStartController.class)
public class HandoverStartExceptionHandler {

    record ApiError(String code, String message, String traceId) {}

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ApiError> unauthorized() {
        return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED", "로그인 정보가 유효하지 않습니다.");
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> forbidden() {
        return error(HttpStatus.FORBIDDEN, "TASK_NOT_ALLOWED", "대리 권한이 없거나 허용되지 않은 업무가 있습니다.");
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ApiError> invalid() {
        // JSON 파서 예외에는 요청 본문이 포함될 수 있다.
        return error(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "입력값을 확인해 주세요.");
    }

    @ExceptionHandler(StartException.class)
    ResponseEntity<ApiError> startError(StartException exception) {
        return switch (exception.getCode()) {
            case INVALID_INPUT -> invalid();
            case TASK_NOT_ALLOWED -> forbidden();
            case NOT_FOUND -> error(HttpStatus.NOT_FOUND, "NOT_FOUND", "대상을 찾을 수 없습니다.");
            case AUTH_REQUIRED -> unauthorized();
            case SETTINGS_CHANGED -> error(HttpStatus.CONFLICT, "SETTINGS_CHANGED", "업무 설정이 변경되었습니다.");
            case HANDOVER_ACTIVE -> error(HttpStatus.CONFLICT, "HANDOVER_ACTIVE", "진행 중인 인계가 있습니다.");
            case SHARE_DATE_PASSED -> error(HttpStatus.CONFLICT, "SHARE_DATE_PASSED", "공유 기한이 지났습니다.");
            case TOO_MANY_REQUESTS -> error(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS",
                    "잠시 후 다시 시도해 주세요.");
            case IDEMPOTENCY_KEY_REUSED -> error(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                    "같은 요청 키가 다른 내용에 사용됐습니다.");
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
