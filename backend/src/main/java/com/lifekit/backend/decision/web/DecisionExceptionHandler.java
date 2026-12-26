package com.lifekit.backend.decision.web;

import com.lifekit.backend.decision.service.DecisionException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = TaskDecisionController.class)
public class DecisionExceptionHandler {

    record ApiError(String code, String message, String traceId) {}

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class})
    ResponseEntity<ApiError> invalid() {
        return error(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "입력값을 확인해 주세요.");
    }

    @ExceptionHandler(DecisionException.class)
    ResponseEntity<ApiError> decisionError(DecisionException exception) {
        return switch (exception.getCode()) {
            case INVALID_INPUT -> invalid();
            case REQUEST_DECIDED -> error(HttpStatus.CONFLICT, "REQUEST_DECIDED", "이미 응답한 업무입니다.");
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
