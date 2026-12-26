package com.lifekit.backend.accesslog.web;

import com.lifekit.backend.accesslog.service.AccessLogException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class AccessLogExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(AccessLogExceptionHandler.class);

    record ApiError(String code, String message, String traceId) {}

    @ExceptionHandler(AccessLogException.class)
    ResponseEntity<ApiError> handle(AccessLogException exception) {
        return switch (exception.getCode()) {
            case INVALID_LINK -> error(exception, HttpStatus.UNAUTHORIZED, "유효하지 않은 문자 링크입니다.");
            case REQUEST_FORBIDDEN -> error(exception, HttpStatus.FORBIDDEN, "현재 상태에서는 이 업무에 접근할 수 없습니다.");
            case ACCESS_ENDED -> error(exception, HttpStatus.GONE, "공유 기한이 지났거나 인계가 종료되었습니다.");
            case INTERNAL_ERROR -> error(exception, HttpStatus.INTERNAL_SERVER_ERROR, "요청을 처리하지 못했습니다.");
        };
    }

    private ResponseEntity<ApiError> error(AccessLogException exception, HttpStatus status, String message) {
        String traceId = UUID.randomUUID().toString();
        String code = exception.getCode().name();
        // LINK-03 오류에는 토큰, 내부 ID, SQL, 복호화 실패 원문을 포함하지 않는다.
        log.debug("LINK-03 code={} traceId={}", code, traceId);
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new ApiError(code, message, traceId));
    }
}
