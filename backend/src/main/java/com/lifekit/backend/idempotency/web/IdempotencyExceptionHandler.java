package com.lifekit.backend.idempotency.web;

import com.lifekit.backend.idempotency.service.IdempotencyException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class IdempotencyExceptionHandler {

    record ApiError(String code, String message, String traceId) {}

    @ExceptionHandler(IdempotencyException.class)
    ResponseEntity<ApiError> handle(IdempotencyException exception) {
        return switch (exception.getCode()) {
            case INVALID_INPUT -> error(exception, HttpStatus.BAD_REQUEST, "요청의 경로 또는 헤더를 확인해 주세요.");
            case TASK_NOT_ALLOWED -> error(exception, HttpStatus.FORBIDDEN, "대리 권한이 없거나 허용되지 않은 업무가 있습니다.");
            case FORBIDDEN -> error(exception, HttpStatus.FORBIDDEN, "허용되지 않은 작업입니다.");
            case REQUEST_FORBIDDEN -> error(exception, HttpStatus.FORBIDDEN, "현재 상태에서는 이 업무에 접근할 수 없습니다.");
            case IDEMPOTENCY_KEY_REUSED -> error(exception, HttpStatus.CONFLICT, "같은 요청 키가 다른 내용에 사용됐습니다.");
            case WORK_COMPLETED -> error(exception, HttpStatus.CONFLICT, "이미 완료한 업무입니다.");
            case ACCESS_ENDED -> error(exception, HttpStatus.GONE, "공유 기한이 지났거나 인계가 종료되었습니다.");
        };
    }

    private ResponseEntity<ApiError> error(IdempotencyException exception, HttpStatus status, String message) {
        // 요청 키와 요청 본문은 오류 응답이나 추적 ID에 포함하지 않는다.
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new ApiError(exception.getCode().name(), message, UUID.randomUUID().toString()));
    }
}
