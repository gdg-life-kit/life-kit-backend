package com.lifekit.backend.handover.end.web;

import com.lifekit.backend.handover.end.service.HandoverEndException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = HandoverEndController.class)
public class HandoverEndExceptionHandler {

    record ApiError(String code, String message, String traceId) {}

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ApiError> unauthorized() {
        return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED", "로그인 정보가 유효하지 않습니다.");
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> forbidden() {
        return error(HttpStatus.FORBIDDEN, "FORBIDDEN", "허용되지 않은 작업입니다.");
    }

    @ExceptionHandler(HandoverEndException.class)
    ResponseEntity<ApiError> endError(HandoverEndException exception) {
        return switch (exception.getCode()) {
            case INVALID_INPUT -> error(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "요청의 경로 또는 헤더를 확인해 주세요.");
            case FORBIDDEN -> forbidden();
            case NOT_FOUND -> error(HttpStatus.NOT_FOUND, "NOT_FOUND", "대상을 찾을 수 없습니다.");
            case AUTH_REQUIRED -> unauthorized();
            case HANDOVER_ENDED -> error(HttpStatus.CONFLICT, "HANDOVER_ENDED", "이미 종료된 인계입니다.");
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
