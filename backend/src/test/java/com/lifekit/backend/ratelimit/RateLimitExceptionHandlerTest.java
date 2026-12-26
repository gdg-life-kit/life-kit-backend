package com.lifekit.backend.ratelimit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

class RateLimitExceptionHandlerTest {

    // 실제 HAND-02 연결 전까지 요청 제한과 업무 호출 순서만 분리해 검증한다.
    @RestController
    class TestEndpoint {
        private final RateLimitService service = new RateLimitService(
                new RateLimitPolicy(10, Map.of(RateLimitType.HAND_02, 2), Map.of()),
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        private int calls;

        @PostMapping("/test/start")
        void start() {
            service.checkHandoverStart(1);
            calls++;
        }
    }

    @Test
    void repeatedAndChangedKeysShareQuotaAndReturnApiError() throws Exception {
        var endpoint = new TestEndpoint();
        var mvc = MockMvcBuilders.standaloneSetup(endpoint)
                .setControllerAdvice(new RateLimitExceptionHandler()).build();
        String key = UUID.randomUUID().toString();
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/test/start").header("Idempotency-Key", key)).andExpect(status().isOk());
        }
        for (String retry : new String[] {key, UUID.randomUUID().toString()}) {
            mvc.perform(post("/test/start").header("Idempotency-Key", retry))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(header().string("Retry-After", "60"))
                    .andExpect(header().string("Access-Control-Expose-Headers", "Retry-After"))
                    .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
                    .andExpect(jsonPath("$.message").value("잠시 후 다시 시도해 주세요."))
                    .andExpect(jsonPath("$.traceId").isNotEmpty());
        }
        assertEquals(2, endpoint.calls);
    }
}
