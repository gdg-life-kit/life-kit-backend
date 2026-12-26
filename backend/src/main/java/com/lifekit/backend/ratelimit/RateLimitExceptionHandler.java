package com.lifekit.backend.ratelimit;

import java.util.Map;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// 업무별 일반 예외 처리기가 요청 제한 초과를 500으로 변환하기 전에 처리한다.
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class RateLimitExceptionHandler {

    static void addRetryAfter(HttpHeaders headers, RateLimitExceededException denial) {
        headers.set(HttpHeaders.RETRY_AFTER, Long.toString(denial.retryAfterSeconds()));
        // 허용 출처는 기존 CORS 정책을 따른다. 오류 응답에서는 대기 시간만 추가로 노출한다.
        headers.add(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, HttpHeaders.RETRY_AFTER);
    }

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<Map<String, String>> handle(RateLimitExceededException exception) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .headers(headers -> addRetryAfter(headers, exception))
                .cacheControl(CacheControl.noStore())
                .body(Map.of(
                        "code", "TOO_MANY_REQUESTS",
                        "message", exception.getMessage(),
                        "traceId", "tr_" + UUID.randomUUID()));
    }
}
