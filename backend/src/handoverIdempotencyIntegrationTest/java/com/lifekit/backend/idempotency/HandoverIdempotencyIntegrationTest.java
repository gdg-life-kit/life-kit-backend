package com.lifekit.backend.idempotency;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.handover.end.service.EndLinkRevoker;
import com.lifekit.backend.handover.end.service.EndSmsStopper;
import com.lifekit.backend.handover.start.service.SnapshotCipher;
import com.lifekit.backend.handover.start.service.TaskSmsQueue;
import com.lifekit.backend.sms.entity.SmsMessage;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsMessageService;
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
        "spring.datasource.url=jdbc:tc:mysql:8.4:///handover_keys",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/handover-keys/schema.sql")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        "ALTER TABLE handovers ADD ended_at DATETIME(6), ADD ended_by BIGINT",
        "ALTER TABLE handover_tasks ADD access_revoked_at DATETIME(6), ADD version BIGINT NOT NULL DEFAULT 0",
        "ALTER TABLE task_share_settings ADD expiry_notified_at DATETIME(6) INVISIBLE, ADD updated_at DATETIME(6) INVISIBLE",
        "CREATE TABLE task_progress_logs (id BIGINT PRIMARY KEY)"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "file:db/pending/create_idempotency_keys.sql", "/handover-keys/create_task_access_tokens.sql",
        "/handover-keys/create_sms_messages.sql"
})
@Sql(statements = {"DELETE FROM sms_messages", "DELETE FROM task_access_tokens", "DELETE FROM idempotency_keys"})
@Sql("/handover-keys/data.sql")
class HandoverIdempotencyIntegrationTest {

    private static final String BODY = """
            {"settingsVersion":3,"taskIds":["tk_31","tk_32","tk_33"]}
            """;
    // 같은 회원과 UUID라도 시작과 종료는 경로별로 독립된 요청이다.
    private final String key = UUID.randomUUID().toString();
    private MockMvc mvc;

    @Autowired JdbcTemplate jdbc;
    @Autowired SmsMessageService sms;
    @MockitoBean SnapshotCipher cipher;
    @MockitoSpyBean TaskSmsQueue queue;
    @MockitoSpyBean EndLinkRevoker links;
    @MockitoSpyBean EndSmsStopper stopper;

    @BeforeEach
    void prepare(@Autowired WebApplicationContext context) {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(cipher.reencrypt(anyLong(), any(), anyString())).thenReturn(new SnapshotCipher.Encrypted("label", "value"));
        jdbc.update("UPDATE task_share_settings SET share_until = UTC_TIMESTAMP(6) + INTERVAL 1 DAY");
        // 자동 증가 ID로 테스트마다 별도 회원을 만들어 #46의 요청 횟수가 다른 테스트에 영향을 주지 않게 한다.
        jdbc.update("DELETE FROM users");
        jdbc.update("""
                INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
                (1, 'user_a', 'owner', 'dummy-a', 'GENERAL', NOW(), NOW()),
                (NULL, 'user_b', 'delegate', 'dummy-b', 'GENERAL', NOW(), NOW())
                """);
        jdbc.update("UPDATE delegations SET delegate_id = (SELECT id FROM users WHERE public_id='user_b')");
    }

    private MockHttpServletRequestBuilder request(String path) {
        var jwt = Jwt.withTokenValue(UUID.randomUUID().toString()).header("typ", "JWT")
                .subject("user_b").audience(List.of("life-kit-member")).build();
        return post(path).principal(UsernamePasswordAuthenticationToken.authenticated(jwt, null, List.of()))
                .header("Idempotency-Key", key);
    }

    private MockHttpServletRequestBuilder start() {
        return request("/api/v1/delegations/dl_A/handovers").contentType("application/json").content(BODY);
    }

    private MockHttpServletRequestBuilder end() {
        var id = jdbc.queryForObject("SELECT public_id FROM handovers", String.class);
        return request("/api/v1/handovers/" + id + "/end");
    }

    private String created() throws Exception {
        return mvc.perform(start()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.requests.length()").value(3))
                .andReturn().getResponse().getContentAsString();
    }

    private int count(String from) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + from, Integer.class);
    }

    private List<String> concurrent(Callable<String> operation) throws Exception {
        var barrier = new CyclicBarrier(2);
        Callable<String> call = () -> {
            barrier.await(10, TimeUnit.SECONDS);
            return operation.call();
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = pool.invokeAll(List.of(call, call), 30, TimeUnit.SECONDS);
            return List.of(results.getFirst().get(), results.getLast().get());
        }
    }

    @Test
    void simultaneousRetriesReserveStopAndRevokeOnlyOnce() throws Exception {
        var responses = concurrent(this::created);
        assertThat(responses.getFirst()).isEqualTo(responses.getLast());
        assertThat(count("handovers")).isOne();
        assertThat(count("handover_recipients")).isEqualTo(2);
        var ids = sms.dueIds(10);
        assertThat(ids).hasSize(3);
        assertThat(sms.dispatch(ids.getFirst(), (attempt, task, phone, token) ->
                new SmsSender.Accepted(attempt.providerKey()))).isTrue();
        assertThat(sms.dispatch(ids.get(1), (attempt, task, phone, token) ->
                new SmsSender.Rejected(SmsMessage.Failure.TEMPORARY))).isTrue();

        // 재응답은 최초 예약 결과다. 실제 발송 상태나 재시도 시각을 초기화해서는 안 된다.
        assertThat(created()).isEqualTo(responses.getFirst());
        verify(queue, times(3)).enqueue(anyLong(), anyString());
        assertThat(count("sms_messages WHERE status='SENT'")).isOne();
        assertThat(count("sms_messages WHERE next_retry_at IS NOT NULL AND last_attempt_at IS NOT NULL")).isOne();
        assertThat(count("task_access_tokens WHERE revoked_at IS NULL")).isOne();

        var confirmations = concurrent(() -> mvc.perform(end()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(confirmations).filteredOn(body -> body.contains("tk_31")).hasSize(1);
        assertThat(count("idempotency_keys WHERE result_handover_id IS NOT NULL")).isEqualTo(2);
        assertThat(count("task_access_tokens WHERE revoked_at IS NULL")).isZero();
        assertThat(count("sms_messages WHERE stop_reason='HANDOVER_ENDED' AND next_retry_at IS NULL")).isEqualTo(2);
        assertThat(count("sms_messages WHERE status='SENT'")).isOne();
        mvc.perform(start()).andExpect(status().isForbidden());
        jdbc.update("UPDATE delegations SET status='REVOKED'");
        mvc.perform(end()).andExpect(status().isOk()).andExpect(jsonPath("$.clearedTaskIds").isEmpty());
        verify(links).revokeAll(anyLong(), any());
        verify(stopper).stopPending(anyLong(), any());
    }

    @Test
    void changedBodyAndLimitDoNotRepeatReservations() throws Exception {
        String original = created();
        mvc.perform(start().content(BODY.replace("tk_31", "tk_new"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        for (int i = 0; i < 3; i++) {
            assertThat(created()).isEqualTo(original);
        }
        mvc.perform(start()).andExpect(status().isTooManyRequests());
        verify(queue, times(3)).enqueue(anyLong(), anyString());
        assertThat(count("idempotency_keys")).isOne();
        assertThat(count("sms_messages")).isEqualTo(3);
        assertThat(count("task_access_tokens")).isZero();
    }

    // 최초 선점 INSERT 이후 결과 ID를 기록하는 UPDATE만 실패시켜 업무 변경까지 롤백되는지 확인한다.
    private void failResultWrite(MockHttpServletRequestBuilder request, boolean ending) throws Exception {
        // 종료 검증에서는 이미 저장된 시작 결과를 허용한다.
        String allowStart = ending ? " OR request_path NOT LIKE '%/end'" : "";
        jdbc.execute("ALTER TABLE idempotency_keys ADD CONSTRAINT reject_result "
                + "CHECK (result_handover_id IS NULL" + allowStart + ")");
        try {
            mvc.perform(request).andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
        } finally {
            jdbc.execute("ALTER TABLE idempotency_keys DROP CHECK reject_result");
        }
    }

    @Test
    void startResultFailureRollsBackReservationsAndAllowsRetry() throws Exception {
        failResultWrite(start(), false);
        verify(queue, times(3)).enqueue(anyLong(), anyString());
        assertThat(count("idempotency_keys")).isZero();
        assertThat(count("handovers")).isZero();
        assertThat(count("sms_messages")).isZero();
        created();
        assertThat(sms.dueIds(10)).hasSize(3);
    }

    @Test
    void endResultFailureRestoresAccessAndQueueUntilRetry() throws Exception {
        created();
        var ids = sms.dueIds(10);
        assertThat(sms.dispatch(ids.getFirst(), (attempt, task, phone, token) ->
                new SmsSender.Accepted(attempt.providerKey()))).isTrue();
        failResultWrite(end(), true);
        verify(links).revokeAll(anyLong(), any());
        verify(stopper).stopPending(anyLong(), any());
        assertThat(count("handovers WHERE status='ACTIVE'")).isOne();
        assertThat(count("idempotency_keys")).isOne();
        assertThat(count("task_access_tokens WHERE revoked_at IS NULL")).isOne();
        assertThat(sms.dueIds(10)).hasSize(2);
        mvc.perform(end()).andExpect(status().isOk());
        assertThat(count("idempotency_keys")).isEqualTo(2);
        assertThat(count("task_access_tokens WHERE revoked_at IS NULL")).isZero();
        assertThat(sms.dueIds(10)).isEmpty();
    }
}
