package com.lifekit.backend.sms;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.handover.start.dto.StartInput;
import com.lifekit.backend.handover.start.dto.Started;
import com.lifekit.backend.handover.start.service.HandoverStartService;
import com.lifekit.backend.handover.start.service.SnapshotCipher;
import com.lifekit.backend.handover.start.service.StartException;
import com.lifekit.backend.handover.start.service.StartRateLimiter;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsMessageService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;

@SpringBootTest(properties = {
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///start_sms",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/start/schema.sql")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        "ALTER TABLE handover_tasks ADD COLUMN access_revoked_at DATETIME(6)",
        "CREATE TABLE task_progress_logs (id BIGINT PRIMARY KEY)"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/db/migration/V14__create_idempotency_keys.sql", "/db/migration/V12__create_task_access_tokens.sql",
        "/db/migration/V13__create_sms_messages.sql"
})
@Sql(statements = {"DELETE FROM sms_messages", "DELETE FROM task_access_tokens", "DELETE FROM idempotency_keys"})
@Sql("/start/data.sql")
class HandoverSmsIntegrationTest {

    @Autowired HandoverStartService handovers;
    @Autowired SmsMessageService sms;
    @Autowired TaskAccessTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean StartRateLimiter limiter;
    @MockitoBean SnapshotCipher cipher;

    private final String key = UUID.randomUUID().toString();
    private final StartInput input = new StartInput(3, List.of("tk_31", "tk_32", "tk_33"));

    @BeforeEach
    void prepare() {
        jdbc.update("UPDATE task_share_settings SET share_until = UTC_TIMESTAMP(6) + INTERVAL 1 DAY");
        when(cipher.reencrypt(anyLong(), any(), anyString())).thenReturn(new SnapshotCipher.Encrypted("label", "value"));
    }

    @Test
    void queuesByTaskAndIssuesOnlyAtDispatchEvenWhenStartIsReplayed() {
        var original = start();
        assertThat(original.requests()).hasSize(3)
                .allMatch(request -> request.deliveryStatus() == Started.DeliveryStatus.QUEUED);
        assertThat(count("handover_recipients")).isEqualTo(2);
        assertThat(count("sms_messages WHERE recipient_phone_number = 'dummyA'")).isEqualTo(2);
        assertThat(count("task_access_tokens")).isZero();
        var due = sms.dueIds(10);
        assertThat(due).hasSize(3);
        assertThat(sms.dispatch(due.getFirst(), (attempt, task, phone, token) -> {
            assertThat(tokens.resolveTaskId(token.forDelivery())).isEqualTo(task);
            return new SmsSender.Accepted(attempt.providerKey());
        })).isTrue();
        assertThat(start()).isEqualTo(original);
        assertThat(count("task_access_tokens")).isOne();
        assertThat(count("sms_messages WHERE status = 'SENT'")).isOne();
        assertThat(sms.dueIds(10)).hasSize(2);
    }

    @Test
    void concurrentReplayCreatesOnlyOneBatch() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            var ready = new CountDownLatch(2);
            var calls = pool.invokeAll(java.util.Collections.nCopies(2, (java.util.concurrent.Callable<Started>) () -> {
                ready.countDown();
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                return start();
            }), 30, TimeUnit.SECONDS);
            assertThat(calls.getFirst().get()).isEqualTo(calls.getLast().get());
        }
        assertThat(count("handovers")).isOne();
        assertThat(count("idempotency_keys")).isOne();
        assertThat(count("sms_messages")).isEqualTo(3);
    }

    @Test
    void lastReservationFailureRollsBackSnapshotsEarlierMessagesAndKey() {
        // 마지막 업무의 예약만 거부해 앞선 두 예약까지 함께 취소되는지 검증한다.
        jdbc.execute("ALTER TABLE sms_messages ADD CONSTRAINT reject_last CHECK (recipient_phone_number <> 'dummyB')");
        try {
            assertThatThrownBy(this::start).isInstanceOfSatisfying(StartException.class,
                    e -> assertThat(e.getCode()).isEqualTo(StartException.Code.INTERNAL_ERROR));
        } finally {
            jdbc.execute("ALTER TABLE sms_messages DROP CHECK reject_last");
        }
        for (String table : List.of("handovers", "handover_recipients", "handover_tasks",
                "handover_task_fields", "sms_messages", "task_access_tokens", "idempotency_keys")) {
            assertThat(count(table)).as(table).isZero();
        }
        start();
        assertThat(count("sms_messages")).isEqualTo(3);
        assertThat(count("handover_task_fields")).isEqualTo(2);
    }

    @Test
    void revokedDelegationBlocksReplayAndDispatchBeforeIssuance() {
        start();
        jdbc.update("UPDATE delegations SET status = 'REVOKED' WHERE id = 10");
        assertThatThrownBy(this::start).isInstanceOfSatisfying(StartException.class,
                e -> assertThat(e.getCode()).isEqualTo(StartException.Code.TASK_NOT_ALLOWED));
        for (long id : sms.dueIds(10)) {
            assertThat(sms.dispatch(id, (attempt, task, phone, token) -> { throw new AssertionError(); })).isFalse();
        }
        assertThat(count("sms_messages WHERE stop_reason = 'DELEGATION_ENDED'")).isEqualTo(3);
        assertThat(count("task_access_tokens")).isZero();
    }

    private Started start() {
        return handovers.start(2, "dl_A", key, input);
    }

    private int count(String from) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + from, Integer.class);
    }
}
