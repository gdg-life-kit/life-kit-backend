package com.lifekit.backend.tasklink.web;

import com.lifekit.backend.tasklink.service.TaskLinkException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// 업무별 일반 예외 처리기가 문자 링크 오류를 500으로 변환하기 전에 처리한다.
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class TaskLinkExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(TaskLinkExceptionHandler.class);

    record ApiError(String code, String message, String traceId) {}

    @ExceptionHandler(TaskLinkException.class)
    ResponseEntity<ApiError> handle(TaskLinkException exception) {
        return switch (exception.getCode()) {
            case INVALID_LINK -> error(exception, HttpStatus.UNAUTHORIZED, "유효하지 않은 문자 링크입니다.");
            case REQUEST_FORBIDDEN -> error(exception, HttpStatus.FORBIDDEN, "현재 상태에서는 이 업무에 접근할 수 없습니다.");
            case REQUEST_DECIDED -> error(exception, HttpStatus.CONFLICT, "이미 응답한 업무입니다.");
            case WORK_COMPLETED -> error(exception, HttpStatus.CONFLICT, "이미 완료한 업무입니다.");
            case ACCESS_ENDED -> error(exception, HttpStatus.GONE, "공유 기한이 지났거나 인계가 종료되었습니다.");
        };
    }

    private ResponseEntity<ApiError> error(TaskLinkException exception, HttpStatus status, String message) {
        String traceId = UUID.randomUUID().toString();
        String code = exception.getCode().name();
        // 요청 헤더, URL 및 예외 원문을 기록하지 않는다.
        log.debug("TaskLink code={} traceId={}", code, traceId);
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new ApiError(code, message, traceId));
    }
}
