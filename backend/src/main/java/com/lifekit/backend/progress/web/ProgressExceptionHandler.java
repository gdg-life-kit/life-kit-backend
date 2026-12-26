package com.lifekit.backend.progress.web;

import com.lifekit.backend.progress.service.ProgressException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = TaskProgressController.class)
public class ProgressExceptionHandler {

    record ApiError(String code, String message, String traceId) {}

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ApiError> invalid() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "입력값을 확인해 주세요.");
    }

    @ExceptionHandler(ProgressException.class)
    ResponseEntity<ApiError> progressError(ProgressException exception) {
        return switch (exception.getCode()) {
            case INVALID_INPUT -> invalid();
            case WORK_COMPLETED -> error(HttpStatus.CONFLICT, "WORK_COMPLETED", "이미 완료한 업무입니다.");
            case IDEMPOTENCY_KEY_REUSED -> error(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                    "같은 요청 키가 다른 내용에 사용됐습니다.");
            case INVALID_LINK -> error(HttpStatus.UNAUTHORIZED, "INVALID_LINK", "유효하지 않은 문자 링크입니다.");
            case REQUEST_FORBIDDEN -> error(HttpStatus.FORBIDDEN, "REQUEST_FORBIDDEN",
                    "현재 상태에서는 이 업무에 접근할 수 없습니다.");
            case ACCESS_ENDED -> error(HttpStatus.GONE, "ACCESS_ENDED", "공유 기한이 지났거나 인계가 종료되었습니다.");
            case TOO_MANY_REQUESTS -> error(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS",
                    "잠시 후 다시 시도해 주세요.");
        };
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> internal() {
        // 내부 예외, 인증 정보 및 조회 데이터는 응답에 포함하지 않는다.
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "요청을 처리하지 못했습니다.");
    }

    private ResponseEntity<ApiError> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new ApiError(code, message, UUID.randomUUID().toString()));
    }
}
