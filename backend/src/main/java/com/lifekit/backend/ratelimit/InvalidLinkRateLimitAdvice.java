package com.lifekit.backend.ratelimit;

import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import tools.jackson.databind.ObjectMapper;

// 헤더 검증은 Controller 실행 전에 끝날 수 있다. 예외 처리기가 만든 오류 응답까지 한 곳에서 집계한다.
@RestControllerAdvice
@RequiredArgsConstructor
public class InvalidLinkRateLimitAdvice implements ResponseBodyAdvice<Object> {

    private final RequestRateLimiter limiter;
    private final RateLimitExceptionHandler errors;
    private final ObjectMapper mapper;

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return JacksonJsonHttpMessageConverter.class.isAssignableFrom(converterType);
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
                                  Class<? extends HttpMessageConverter<?>> converterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (!(response instanceof ServletServerHttpResponse servlet)) {
            return body;
        }
        int status = servlet.getServletResponse().getStatus();
        // HAND-02가 업무 예외로 변환한 경우에도 해당 요청에서 계산한 대기 시간을 유지한다.
        if (status == HttpStatus.TOO_MANY_REQUESTS.value()
                && response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER) == null) {
            var denial = limiter.denial();
            if (denial != null) {
                RateLimitExceptionHandler.addRetryAfter(response.getHeaders(), denial);
            }
        }
        if (status != HttpStatus.UNAUTHORIZED.value()
                || !limiter.isLimitedLinkRequest() || body == null
                || !"INVALID_LINK".equals(mapper.valueToTree(body).path("code").asString(""))) {
            return body;
        }

        try {
            limiter.checkInvalidLink();
            return body;
        } catch (RateLimitExceededException exceeded) {
            // 이미 예외 응답을 쓰는 중이므로 다시 예외를 던지지 않고 같은 429 형식으로 교체한다.
            var error = errors.handle(exceeded);
            response.setStatusCode(error.getStatusCode());
            response.getHeaders().putAll(error.getHeaders());
            return error.getBody();
        }
    }
}
