package com.lifekit.backend.ratelimit;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.decision.service.DecisionRateLimiter;
import com.lifekit.backend.global.config.CorsConfig;
import com.lifekit.backend.preview.service.PreviewRateLimiter;
import com.lifekit.backend.progress.service.ProgressRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.HandlerInterceptor;
import tools.jackson.databind.json.JsonMapper;

@SpringJUnitWebConfig(RequestRateLimiterTest.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@TestPropertySource(properties = {
        "lifekit.rate-limit.limits.hand-02=2",
        "lifekit.rate-limit.limits.link-01=1",
        "lifekit.rate-limit.limits.link-02=1",
        "lifekit.rate-limit.limits.link-04=2",
        "lifekit.rate-limit.limits.invalid-link=2",
        "lifekit.rate-limit.proxy.trusted-addresses[0]=192.0.2.1"
})
class RequestRateLimiterTest {

    private static final String GUEST = "/api/v1/guest/request";
    private static final String START = "/api/v1/delegations/{delegationId}/handovers";
    private static final String KEY = "Idempotency-Key";

    @TestConfiguration
    @EnableWebMvc
    @Import({RateLimitService.class, RequestRateLimiter.class, TaskLinkRateLimiter.class,
            RateLimitExceptionHandler.class, Probe.class,
            InvalidLinkRateLimitAdvice.class, LinkErrors.class})
    static class Config implements WebMvcConfigurer {
        @Bean
        JsonMapper mapper() {
            return JsonMapper.builder().build();
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            // #29의 헤더 검증처럼 Controller 호출 전에 실패하는 경로를 재현한다.
            registry.addInterceptor(new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                    if (request.getParameter("badHeader") != null) {
                        throw new InvalidLink();
                    }
                    return true;
                }
            });
        }
    }

    static class InvalidLink extends RuntimeException {}

    record ErrorBody(String code, String message, String traceId) {}

    @TestComponent
    @RestControllerAdvice
    static class LinkErrors {
        @ExceptionHandler(InvalidLink.class)
        ResponseEntity<ErrorBody> invalid() {
            return ResponseEntity.status(401).body(new ErrorBody("INVALID_LINK", "invalid", "original"));
        }
    }

    @Autowired Probe probe;
    private MockMvc mvc;

    @BeforeEach
    void setup(@Autowired WebApplicationContext context) {
        var cors = new CorsConfig().corsConfigurationSource(new MockEnvironment());
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(new CorsFilter(cors)).build();
    }

    @Test
    void retriesCountOnceEachAndBlockBeforeHandoverLookup() throws Exception {
        String key = UUID.randomUUID().toString();
        mvc.perform(post(START, "dl_A").header(KEY, key)).andExpect(status().isOk());
        mvc.perform(post(START, "dl_A").header(KEY, key)).andExpect(status().isOk());
        blocked(post(START, "dl_B").header(KEY, UUID.randomUUID().toString())
                .header("Origin", "https://life-kit-front.vercel.app"));
        assertThat(probe.starts.lookups).isEqualTo(2);
        assertThat(probe.starts.writes).isOne();
    }

    @Test
    void verifiedTokenHasSeparateLimitsPerApiAndWorkReadIsExcluded() throws Exception {
        mvc.perform(get(GUEST)).andExpect(status().isOk());
        String origin = "https://life-kit-front.vercel.app";
        blocked(get(GUEST + "?extra=1").header("Origin", origin));
        // HEAD는 교차 출처 허용 메서드가 아니다. 동일 출처의 요청 제한도 별도로 확인한다.
        mvc.perform(head(GUEST).header("Origin", origin)).andExpect(status().isForbidden());
        blocked(head(GUEST));
        mvc.perform(post(GUEST + "/decision")).andExpect(status().isOk());
        blocked(post(GUEST + "/decision").header("Origin", origin));
        assertThat(probe.decisions).isOne();
        for (int i = 0; i < 3; i++) {
            mvc.perform(get(GUEST + "/work")).andExpect(status().isOk());
        }
    }

    @Test
    void recordsCheckAccessBeforeReplayAndLimitBeforeLookup() throws Exception {
        String key = UUID.randomUUID().toString();
        mvc.perform(post(GUEST + "/records").header(KEY, key)).andExpect(status().isOk());
        mvc.perform(post(GUEST + "/records").header(KEY, key)).andExpect(status().isOk());
        blocked(post(GUEST + "/records").header(KEY, key).header("Origin", "https://life-kit-front.vercel.app"));
        mvc.perform(post(GUEST + "/records").header(KEY, key).param("ended", "true"))
                .andExpect(status().isGone());
        assertThat(probe.records.lookups).isEqualTo(2);
        assertThat(probe.records.writes).isOne();
    }

    @Test
    void cannotReuseSuccessfulCheckForAnotherSubjectOrRetryAfterDenial() {
        var limits = new RateLimitService(new RateLimitPolicy(10, Map.of(RateLimitType.HAND_02, 1), Map.of()),
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        var addresses = new ClientAddressResolver(null);
        var first = new RequestRateLimiter(limits, addresses, new MockHttpServletRequest());
        first.checkHandoverStart(1);
        assertThatThrownBy(() -> first.checkHandoverStart(2)).isInstanceOf(IllegalStateException.class);

        var second = new RequestRateLimiter(limits, addresses, new MockHttpServletRequest());
        assertThatThrownBy(() -> second.checkHandoverStart(1)).isInstanceOf(RateLimitExceededException.class);
        assertThatThrownBy(() -> second.checkHandoverStart(2)).isInstanceOf(RateLimitExceededException.class);
    }

    @Test
    void untrustedHeadersCannotSplitInvalidQuotaAcrossRoutes() throws Exception {
        String peer = "192.0.2.20";
        mvc.perform(invalid(get(GUEST), peer, "192.0.2.21")).andExpect(status().isUnauthorized());
        mvc.perform(invalid(post(GUEST + "/decision"), peer, "192.0.2.22")).andExpect(status().isUnauthorized());
        blocked(invalid(post(GUEST + "/records").header(KEY, UUID.randomUUID().toString()), peer, "192.0.2.23"));
        mvc.perform(invalid(get(GUEST + "/work"), peer, "192.0.2.24")).andExpect(status().isUnauthorized());
    }

    @Test
    void trustedProxyIsolatesClientsAndIgnoresSpoofedPrefix() throws Exception {
        String proxy = "192.0.2.1";
        for (int i = 0; i < 2; i++) {
            mvc.perform(invalid(get(GUEST), proxy, "192.0.2.30")).andExpect(status().isUnauthorized());
        }
        blocked(invalid(get(GUEST), proxy, "192.0.2.31, 192.0.2.30"));
        mvc.perform(invalid(get(GUEST), proxy, "192.0.2.31")).andExpect(status().isUnauthorized());
    }

    @Test
    void headerAndLookupFailuresShareQuotaWithoutDoubleCounting() throws Exception {
        var peer = "192.0.2.41";
        mvc.perform(invalid(get(GUEST), peer, "").param("badHeader", "true"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.traceId").value("original"));
        mvc.perform(invalid(post(GUEST + "/decision"), peer, ""))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_LINK"));
        blocked(invalid(get(GUEST), peer, "").param("badHeader", "true"));
        mvc.perform(invalid(get(GUEST + "/work"), peer, "").param("badHeader", "true"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unrelatedErrorsAndOtherRoutesNeverConsumeInvalidLinkQuota() throws Exception {
        var peer = "192.0.2.42";
        for (int code : new int[] {401, 403, 409, 410, 500}) {
            mvc.perform(invalid(get(GUEST), peer, "").param("failure", Integer.toString(code)))
                    .andExpect(status().is(code));
            mvc.perform(invalid(post(START, "dl_A"), peer, "").param("badHeader", "true"))
                    .andExpect(status().isUnauthorized());
        }
        for (int i = 0; i < 2; i++) {
            mvc.perform(invalid(get(GUEST), peer, "").param("badHeader", "true"))
                    .andExpect(status().isUnauthorized());
        }
        blocked(invalid(get(GUEST), peer, "").param("badHeader", "true"));
    }

    @Test
    void exhaustedInvalidQuotaStillAllowsAuthenticatedRequestsFromSameAddress() throws Exception {
        var peer = "192.0.2.43";
        mvc.perform(invalid(head(GUEST), peer, "").param("badHeader", "true"))
                .andExpect(status().isUnauthorized());
        mvc.perform(invalid(get(GUEST), peer, "")).andExpect(status().isUnauthorized());
        blocked(invalid(post(GUEST + "/records").header(KEY, UUID.randomUUID().toString()), peer, ""));
        mvc.perform(get(GUEST).with(request -> {
            request.setRemoteAddr(peer);
            return request;
        })).andExpect(status().isOk());
    }

    private MockHttpServletRequestBuilder invalid(MockHttpServletRequestBuilder builder, String peer, String chain) {
        return builder.param("invalid", "true").header("X-Forwarded-For", chain).with(request -> {
            request.setRemoteAddr(peer);
            return request;
        });
    }

    @Test
    void unrelatedTooManyRequestsHasNoInventedDelay() throws Exception {
        mvc.perform(get(GUEST).param("failure", "429"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().doesNotExist("Retry-After"));
    }

    private void blocked(MockHttpServletRequestBuilder builder) throws Exception {
        var response = mvc.perform(builder)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(header().stringValues("Access-Control-Expose-Headers", "Retry-After"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
                .andExpect(jsonPath("$.traceId").isNotEmpty()).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("192.0.2.", "Idempotency-Key");
    }

    // #40 연동 전까지 기존 결과 조회와 최초 업무 저장 횟수를 구분한다.
    static class Results {
        final Set<String> keys = new HashSet<>();
        int lookups;
        int writes;

        void execute(String key) {
            lookups++;
            if (keys.add(key)) {
                writes++;
            }
        }
    }

    // 테스트에서만 인증 결과를 대체한다. 회원·토큰 ID는 클라이언트 입력에서 얻지 않는다.
    @TestComponent
    @RestController
    static class Probe {
        private final RequestRateLimiter limiter;
        private final PreviewRateLimiter preview;
        private final DecisionRateLimiter decision;
        private final ProgressRateLimiter progress;
        final Results starts = new Results();
        final Results records = new Results();
        int decisions;

        Probe(RequestRateLimiter limiter, PreviewRateLimiter preview, DecisionRateLimiter decision,
              ProgressRateLimiter progress) {
            this.limiter = limiter;
            this.preview = preview;
            this.decision = decision;
            this.progress = progress;
        }

        @PostMapping(START)
        void start(@RequestHeader(KEY) String key) {
            limiter.checkHandoverStart(1);
            limiter.checkHandoverStart(1);
            starts.execute(key);
        }

        @GetMapping({GUEST, GUEST + "/work"})
        ResponseEntity<?> read(@RequestParam(defaultValue = "false") boolean invalid,
                               @RequestParam(required = false) Integer failure) {
            if (failure != null) {
                return ResponseEntity.status(failure).body(Map.of("code", failure == 401 ? "UNAUTHORIZED" : "INVALID_LINK"));
            }
            if (invalid) {
                throw new InvalidLink();
            }
            preview.checkTaskLink(2);
            return ResponseEntity.ok().build();
        }

        @PostMapping(GUEST + "/decision")
        ResponseEntity<Void> decide(@RequestParam(defaultValue = "false") boolean invalid) {
            if (invalid) {
                decision.checkInvalidLink();
                throw new InvalidLink();
            }
            decision.checkTaskLink(2);
            decisions++;
            return ResponseEntity.ok().build();
        }

        @PostMapping(GUEST + "/records")
        ResponseEntity<Void> record(@RequestHeader(KEY) String key, @RequestParam(defaultValue = "false") boolean invalid,
                                    @RequestParam(defaultValue = "false") boolean ended) {
            if (invalid) {
                throw new InvalidLink();
            }
            if (ended) {
                return ResponseEntity.status(410).build();
            }
            progress.checkTaskLink(2);
            limiter.checkTaskLink(2);
            records.execute(key);
            return ResponseEntity.ok().build();
        }
    }
}
