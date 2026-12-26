package com.lifekit.backend.work.web;

import com.lifekit.backend.work.service.WorkException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = TaskWorkController.class)
public class WorkExceptionHandler {

    record ApiError(String code, String message, String traceId) {}

    @ExceptionHandler(WorkException.class)
    ResponseEntity<ApiError> workError(WorkException exception) {
        return switch (exception.getCode()) {
            case INVALID_LINK -> error(HttpStatus.UNAUTHORIZED, "INVALID_LINK", "유효하지 않은 문자 링크입니다.");
            case REQUEST_FORBIDDEN -> error(HttpStatus.FORBIDDEN, "REQUEST_FORBIDDEN",
                    "현재 상태에서는 이 업무에 접근할 수 없습니다.");
            case ACCESS_ENDED -> error(HttpStatus.GONE, "ACCESS_ENDED", "공유 기한이 지났거나 인계가 종료되었습니다.");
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
