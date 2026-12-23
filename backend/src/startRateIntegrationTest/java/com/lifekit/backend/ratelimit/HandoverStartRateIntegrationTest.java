package com.lifekit.backend.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.handover.start.service.SnapshotCipher;
import com.lifekit.backend.idempotency.service.RequestIdempotency;
import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///start_rate",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Import(HandoverStartRateIntegrationTest.Window.class)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/start-rate/schema.sql")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        "ALTER TABLE handover_tasks ADD COLUMN access_revoked_at DATETIME(6)",
        "CREATE TABLE task_progress_logs (id BIGINT PRIMARY KEY)"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/start-rate/create_idempotency_keys.sql", "/start-rate/create_task_access_tokens.sql",
        "/start-rate/create_sms_messages.sql"
})
@Sql(statements = {"DELETE FROM sms_messages", "DELETE FROM task_access_tokens", "DELETE FROM idempotency_keys"})
@Sql("/start-rate/data.sql")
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
    private MockMvc mvc;
    private final String key = UUID.randomUUID().toString();

    @BeforeEach
    void prepare(@Autowired WebApplicationContext context) {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        window.advance(60);
        jdbc.update("UPDATE task_share_settings SET share_until = UTC_TIMESTAMP(6) + INTERVAL 1 DAY");
        jdbc.update("DELETE FROM users");
        jdbc.update("""
                INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
                (1, 'user_a', 'owner', 'dummy-a', 'GENERAL', NOW(), NOW()),
                (2, 'user_b', 'delegate', 'dummy-b', 'GENERAL', NOW(), NOW()),
                (3, 'user_c', 'member', 'dummy-c', 'GENERAL', NOW(), NOW())
                """);
        when(cipher.reencrypt(anyLong(), any(), anyString())).thenReturn(new SnapshotCipher.Encrypted("label", "value"));
    }

    private MockHttpServletRequestBuilder start(String member, String delegation, String uuid) {
        var jwt = Jwt.withTokenValue(UUID.randomUUID().toString()).header("typ", "JWT")
                .subject(member).audience(List.of("life-kit-member")).build();
        return post("/api/v1/delegations/{delegationId}/handovers", delegation)
                .principal(UsernamePasswordAuthenticationToken.authenticated(jwt, null, List.of()))
                .header("Idempotency-Key", uuid).contentType("application/json")
                .content("""
                        {"settingsVersion":3,"taskIds":["tk_31","tk_32"]}
                        """);
    }

    private void blocked(String delegation, String uuid) throws Exception {
        mvc.perform(start("user_b", delegation, uuid))
                .andExpect(status().isTooManyRequests())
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
    void replayAndNewKeysAreBlockedBeforeIdempotencyUntilWindowExpires() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(start("user_b", "dl_A", key)).andExpect(status().isCreated());
        }
        clearInvocations(keys);
        window.advance(59);
        blocked("dl_A", key);
        blocked("dl_B", UUID.randomUUID().toString());
        verifyNoInteractions(keys);
        expectRows(1);
        window.advance(1);
        mvc.perform(start("user_b", "dl_A", key)).andExpect(status().isCreated());
        expectRows(1);
    }

    @Test
    void rolledBackAttemptsCountOnlyForTheActingMember() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(start("user_b", "dl_B", key)).andExpect(status().isForbidden());
        }
        clearInvocations(keys);
        blocked("dl_A", key);
        verifyNoInteractions(keys);
        expectRows(0);
        jdbc.update("UPDATE delegations SET delegate_id = 3 WHERE id = 10");
        mvc.perform(start("user_c", "dl_A", key)).andExpect(status().isCreated());
        expectRows(1);
    }

    @Test
    void concurrentRequestsShareFiveSlotsAndOneReservationBatch() throws Exception {
        var gate = new CyclicBarrier(6);
        try (var pool = Executors.newFixedThreadPool(6)) {
            Callable<Integer> request = () -> {
                gate.await(10, TimeUnit.SECONDS);
                return mvc.perform(start("user_b", "dl_A", key)).andReturn().getResponse().getStatus();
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
