package com.lifekit.backend.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.handover.start.service.SnapshotCipher;
import com.lifekit.backend.idempotency.service.RequestIdempotency;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///start_rate",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "CORS_ALLOWED_ORIGINS=https://life-kit-front.vercel.app,http://localhost:5173"
})
@ActiveProfiles("dev")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(HandoverStartRateIntegrationTest.Window.class)
@Sql("/sms/start.sql")
class HandoverStartRateIntegrationTest {

    // 요청 제한 시계만 이동한다. 인계 기한과 문자 예약은 실제 시각을 사용한다.
    @TestConfiguration
    static class Window {
        private final Clock clock = mock(Clock.class);
        private Instant now = Instant.EPOCH;

        @Bean
        @Primary
        RateLimitService timedLimits(RateLimitPolicy policy) {
            return new RateLimitService(policy, clock);
        }

        void advance(int seconds) {
            now = now.plusSeconds(seconds);
            when(clock.instant()).thenReturn(now);
        }
    }

    @Autowired Window window;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean SnapshotCipher cipher;
    @MockitoSpyBean RequestIdempotency keys;
    @MockitoSpyBean HandoverStartRateLimiter limits;
    @Autowired TaskAccessTokenService tokens;
    @Autowired MockMvc mvc;
    @Autowired PasswordEncoder passwords;
    // 로그인 자체의 번호별 제한과 HAND-02 회원별 제한을 독립적으로 검증한다.
    private static final AtomicInteger PHONE_SEQUENCE = new AtomicInteger();
    private final String phone = "01000004%03d".formatted(PHONE_SEQUENCE.incrementAndGet());
    private String delegate;
    private final String password = UUID.randomUUID() + "Aa1!";

    @DynamicPropertySource
    static void signingKey(DynamicPropertyRegistry properties) {
        String secret = Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
        properties.add("LIFE_KIT_JWT_SECRET", () -> secret);
    }

    private final String key = UUID.randomUUID().toString();

    @BeforeEach
    void prepare() throws Exception {
        window.advance(60);
        jdbc.update("UPDATE task_share_settings SET share_until = UTC_TIMESTAMP(6) + INTERVAL 1 DAY");
        // 활성 대리인은 소유자별 한 명이다. 다른 회원의 연결로 권한 거부를 검증한다.
        jdbc.update("""
                INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, settings_version, created_at, updated_at)
                VALUES (11, 'dl_B', 3, 1, 'other', 'ACTIVE', 3, NOW(), NOW())
                """);
        jdbc.update("UPDATE users SET phone_number='01000000463' WHERE id=3");
        jdbc.update("UPDATE users SET password_hash = ? WHERE id IN (2,3)", passwords.encode(password));
        jdbc.update("UPDATE users SET phone_number = ? WHERE id = 2", phone);
        delegate = login(phone);
        when(cipher.reencrypt(anyLong(), any(), anyString())).thenReturn(new SnapshotCipher.Encrypted("label", "value"));
    }

    private String login(String phone) throws Exception {
        String json = mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                        .content("""
                                {"phone":"%s","password":"%s"}
                                """.formatted(phone, password)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonPath.<String>read(json, "$.accessToken");
    }

    private MockHttpServletRequestBuilder start(String bearer, String delegation, String uuid) {
        return requestBody(delegation, uuid).header("Authorization", bearer);
    }

    private MockHttpServletRequestBuilder requestBody(String delegation, String uuid) {
        return post("/api/v1/delegations/{delegationId}/handovers", delegation)
                .header("Idempotency-Key", uuid).contentType("application/json")
                .content("""
                        {"settingsVersion":3,"taskIds":["tk_31","tk_32"]}
                        """);
    }

    private void blocked(String delegation, String uuid, int retryAfter) throws Exception {
        mvc.perform(start(delegate, delegation, uuid).header("Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", Integer.toString(retryAfter)))
                .andExpect(header().string("Access-Control-Expose-Headers", "Retry-After"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
                .andExpect(jsonPath("$.message").value("잠시 후 다시 시도해 주세요."))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    private void expectRows(int batches) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_keys", Integer.class)).isEqualTo(batches);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM handovers", Integer.class)).isEqualTo(batches);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM handover_tasks", Integer.class)).isEqualTo(2 * batches);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sms_messages", Integer.class)).isEqualTo(2 * batches);
    }

    @Test
    void preflightAndRejectedOriginsNeverConsumeMemberQuota() throws Exception {
        String path = "/api/v1/delegations/dl_A/handovers";
        mvc.perform(options(path).header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "authorization,content-type,idempotency-key"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
        mvc.perform(start(delegate, "dl_A", key).header("Origin", "https://denied.example"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"))
                .andExpect(header().doesNotExist("Retry-After"));
        verifyNoInteractions(limits, keys);
        expectRows(0);
    }

    @Test
    void authenticationPrecedesMemberQuotaAndReissuedJwtSharesIt() throws Exception {
        // 정상 로그인한 회원도 헤더가 누락되거나 중복되면 집계 전에 차단한다.
        String opaque = Base64.getUrlEncoder().withoutPadding().encodeToString(new SecureRandom().generateSeed(32));
        mvc.perform(requestBody("dl_A", key)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        mvc.perform(start(delegate, "dl_A", key).header("Authorization", delegate))
                .andExpect(status().isUnauthorized());
        mvc.perform(start("Bearer " + opaque, "dl_A", key)).andExpect(status().isUnauthorized());
        verifyNoInteractions(limits, keys);
        expectRows(0);

        for (int i = 0; i < 5; i++) {
            mvc.perform(start(delegate, "dl_A", key)).andExpect(status().isCreated());
        }
        verify(limits, times(5)).check(2L);
        clearInvocations(keys, limits);

        // 한도가 소진되어도 문자 링크는 회원 요청으로 집계하지 않고 인증 단계에서 거부한다.
        long task = jdbc.queryForObject("SELECT MIN(id) FROM handover_tasks", Long.class);
        var deadline = jdbc.queryForObject("SELECT share_until FROM handover_tasks WHERE id = ?",
                LocalDateTime.class, task);
        var link = tokens.issue(task, deadline);
        mvc.perform(start("Bearer " + link.forDelivery(), "dl_A", key))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        verifyNoInteractions(limits, keys);

        // 사용자별 집계이므로 다른 세션의 새 JWT로도 잔여 횟수를 초기화할 수 없다.
        String previous = delegate;
        delegate = login(phone);
        assertThat(delegate.equals(previous)).isFalse();
        blocked("dl_A", key, 60);
        verify(limits).check(2L);
        mvc.perform(requestBody("dl_A", key)).andExpect(status().isUnauthorized());
        verifyNoInteractions(keys);
        expectRows(1);
    }

    private void rejectedBeforeQuota(String bearer) throws Exception {
        mvc.perform(start(bearer, "dl_A", key))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().doesNotExist("Retry-After"))
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        verifyNoInteractions(limits, keys);
    }

    @Test
    void logoutDoesNotResetQuotaOrChargeRejectedRequests() throws Exception {
        mvc.perform(start(delegate, "dl_A", key)).andExpect(status().isCreated());
        String revoked = delegate;
        mvc.perform(delete("/api/v1/auth/session").header("Authorization", revoked))
                .andExpect(status().isNoContent());
        clearInvocations(limits, keys);
        rejectedBeforeQuota(revoked);

        // 첫 세션이 사용한 1회는 유지되고, 회수된 JWT의 재요청은 집계되지 않는다.
        window.advance(15);
        delegate = login(phone);
        for (int i = 0; i < 4; i++) {
            mvc.perform(start(delegate, "dl_A", key)).andExpect(status().isCreated());
        }
        clearInvocations(limits, keys);
        blocked("dl_A", key, 45);
        verify(limits).check(2L);
        verifyNoInteractions(keys);
        clearInvocations(limits);
        rejectedBeforeQuota(revoked);
        expectRows(1);

        // 첫 요청만 만료된 시점에는 정확히 한 자리만 다시 열린다.
        window.advance(45);
        mvc.perform(start(delegate, "dl_A", key)).andExpect(status().isCreated());
        blocked("dl_A", key, 15);
        expectRows(1);
    }

    @Test
    void withdrawalBlocksExistingSessionsBeforeQuotaAndReservation() throws Exception {
        String second = login(phone);
        assertThat(jdbc.update("UPDATE users SET status = 'WITHDRAWN' WHERE id = 2")).isOne();
        rejectedBeforeQuota(delegate);
        rejectedBeforeQuota(second);
        expectRows(0);
    }

    @Test
    void replayAndNewKeysAreBlockedBeforeIdempotencyUntilWindowExpires() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(start(delegate, "dl_A", key)).andExpect(status().isCreated());
        }
        clearInvocations(keys);
        window.advance(59);
        blocked("dl_A", key, 1);
        blocked("dl_B", UUID.randomUUID().toString(), 1);
        verifyNoInteractions(keys);
        expectRows(1);
        window.advance(1);
        mvc.perform(start(delegate, "dl_A", key)).andExpect(status().isCreated());
        expectRows(1);
    }

    @Test
    void rolledBackAttemptsCountOnlyForTheActingMember() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(start(delegate, "dl_B", key)).andExpect(status().isForbidden());
        }
        clearInvocations(keys);
        blocked("dl_A", key, 60);
        verifyNoInteractions(keys);
        expectRows(0);
        jdbc.update("UPDATE delegations SET delegate_id = 3 WHERE id = 10");
        mvc.perform(start(login("01000000463"), "dl_A", key)).andExpect(status().isCreated());
        expectRows(1);
    }

    @Test
    void concurrentRequestsShareFiveSlotsAndOneReservationBatch() throws Exception {
        var gate = new CyclicBarrier(6);
        try (var pool = Executors.newFixedThreadPool(6)) {
            Callable<Integer> request = () -> {
                gate.await(10, TimeUnit.SECONDS);
                return mvc.perform(start(delegate, "dl_A", key)).andReturn().getResponse().getStatus();
            };
            var results = pool.invokeAll(Collections.nCopies(6, request), 30, TimeUnit.SECONDS);
            var statuses = new java.util.ArrayList<Integer>();
            for (var result : results) {
                statuses.add(result.get());
            }
            assertThat(statuses).containsExactlyInAnyOrder(201, 201, 201, 201, 201, 429);
        }
        expectRows(1);
    }
}
