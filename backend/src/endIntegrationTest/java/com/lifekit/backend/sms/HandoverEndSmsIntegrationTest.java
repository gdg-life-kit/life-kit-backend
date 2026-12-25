package com.lifekit.backend.sms;

import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.handover.end.service.EndLinkRevoker;
import com.lifekit.backend.handover.end.service.HandoverEndException;
import com.lifekit.backend.handover.end.service.HandoverEndService;
import com.lifekit.backend.handover.start.dto.StartInput;
import com.lifekit.backend.handover.start.service.HandoverStartService;
import com.lifekit.backend.handover.start.service.SnapshotCipher;
import com.lifekit.backend.handover.start.service.StartRateLimiter;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsDeliveryFailed;
import com.lifekit.backend.sms.service.SmsMessageService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.context.jdbc.Sql;

@SpringBootTest(properties = {
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///end_sms",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@RecordApplicationEvents
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/start/schema.sql")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        "ALTER TABLE handovers ADD ended_at DATETIME(6), ADD ended_by BIGINT",
        "ALTER TABLE handover_tasks ADD access_revoked_at DATETIME(6), ADD version BIGINT NOT NULL DEFAULT 0",
        // #64의 열 목록 없는 INSERT는 세 열만 채운다. #60 전용 열은 명시적으로 조회·갱신한다.
        "ALTER TABLE task_share_settings ADD expiry_notified_at DATETIME(6) INVISIBLE, ADD updated_at DATETIME(6) INVISIBLE",
        "CREATE TABLE task_progress_logs (id BIGINT PRIMARY KEY)"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/db/migration/V14__create_idempotency_keys.sql", "/db/migration/V12__create_task_access_tokens.sql",
        "/db/migration/V13__create_sms_messages.sql"
})
@Sql(statements = {"DELETE FROM sms_messages", "DELETE FROM task_access_tokens", "DELETE FROM idempotency_keys"})
@Sql("/start/data.sql")
class HandoverEndSmsIntegrationTest {

    @Autowired HandoverStartService starts;
    @Autowired HandoverEndService ends;
    @Autowired SmsMessageService sms;
    @Autowired TaskAccessTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationEvents events;
    @MockitoBean StartRateLimiter limiter;
    @MockitoBean SnapshotCipher cipher;
    @MockitoBean EndLinkRevoker links;

    private final String key = UUID.randomUUID().toString();
    private String handover;
    private List<Long> ids;

    @BeforeEach
    void prepare() {
        jdbc.update("UPDATE task_share_settings SET share_until = UTC_TIMESTAMP(6) + INTERVAL 1 DAY");
        when(cipher.reencrypt(anyLong(), any(), anyString())).thenReturn(new SnapshotCipher.Encrypted("label", "value"));
        // #29의 종료 어댑터가 병합되기 전까지 테스트에서 업무 ID를 조회해 실제 회수 서비스를 호출한다.
        doAnswer(call -> {
            long id = call.getArgument(0);
            var tasks = jdbc.queryForList("""
                    SELECT t.id FROM handover_tasks t JOIN handover_recipients r ON r.id=t.handover_recipient_id
                    WHERE r.handover_id=?
                    """, Long.class, id);
            tokens.revokeForTasks(Set.copyOf(tasks));
            return null;
        }).when(links).revokeAll(anyLong(), any());
        handover = starts.start(2, "dl_A", UUID.randomUUID().toString(),
                new StartInput(3, List.of("tk_31", "tk_32", "tk_33"))).handoverId();
        ids = sms.dueIds(10);
        assertThat(ids).hasSize(3);
    }

    @Test
    void endStopsOnlyTargetQueueAndPreservesDispatchHistoryOnReplay() {
        sms.dispatch(ids.get(0), (attempt, task, phone, token) -> new SmsSender.Rejected(TEMPORARY));
        sms.dispatch(ids.get(1), (attempt, task, phone, token) -> new SmsSender.Accepted(attempt.providerKey()));
        jdbc.update("INSERT INTO handovers (public_id, owner_id, initiated_by, status) VALUES ('ho_other', 3, 3, 'ACTIVE')");
        jdbc.update("INSERT INTO handover_recipients (handover_id) SELECT id FROM handovers WHERE owner_id=3");
        jdbc.update("INSERT INTO handover_tasks (public_id, handover_recipient_id) SELECT 'rq_other', MAX(id) FROM handover_recipients");
        long other = sms.enqueue(jdbc.queryForObject("SELECT id FROM handover_tasks WHERE public_id='rq_other'", Long.class), "dummy");

        var result = ends.end(1, handover, key);
        assertThat(ends.end(1, handover, key).endedAt()).isEqualTo(result.endedAt());
        assertThat(sms.dueIds(10)).containsExactly(other);
        assertThat(count("sms_messages WHERE stop_reason='HANDOVER_ENDED' AND next_retry_at IS NULL")).isEqualTo(2);
        assertThat(count("sms_messages WHERE stop_reason='HANDOVER_ENDED' AND last_attempt_at IS NOT NULL")).isOne();
        assertThat(count("sms_messages WHERE status='SENT' AND provider_message_id IS NOT NULL")).isOne();
        assertThat(count("task_access_tokens WHERE revoked_at IS NULL")).isZero();
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    @Test
    void rollbackRestoresPendingMessagesAndLinksThenSameKeyCanEnd() {
        sms.dispatch(ids.getFirst(), (attempt, task, phone, token) -> new SmsSender.Accepted(attempt.providerKey()));
        jdbc.execute("ALTER TABLE sms_messages ADD CONSTRAINT block_stop CHECK (stop_reason IS NULL)");
        try {
            assertThatThrownBy(() -> ends.end(1, handover, key)).isInstanceOf(RuntimeException.class);
        } finally {
            jdbc.execute("ALTER TABLE sms_messages DROP CHECK block_stop");
        }
        assertThat(count("handovers WHERE status='ACTIVE'")).isOne();
        assertThat(count("task_access_tokens WHERE revoked_at IS NULL")).isOne();
        assertThat(count("idempotency_keys")).isOne();
        assertThat(sms.dueIds(10)).hasSize(2);
        ends.end(1, handover, key);
        assertThat(sms.dueIds(10)).isEmpty();
    }

    @Test
    void unauthorizedEndLeavesAllReservationsIntact() {
        assertThatThrownBy(() -> ends.end(3, handover, key)).isInstanceOfSatisfying(HandoverEndException.class,
                e -> assertThat(e.getCode()).isEqualTo(HandoverEndException.Code.FORBIDDEN));
        assertThat(sms.dueIds(10)).isEqualTo(ids);
    }

    @Test
    void endDuringProviderCallPreservesUnknownReceiptAndPreventsLaterRetry() {
        long id = ids.getFirst();
        sms.dispatch(id, (attempt, task, phone, token) -> {
            ends.end(1, handover, key);
            return new SmsSender.Rejected(UNKNOWN);
        });
        assertThat(count("sms_messages WHERE failure_code='UNKNOWN'")).isOne();
        assertThat(sms.confirm(new SmsSender.Attempt(id, 1), key -> new SmsSender.Rejected(TEMPORARY))).isTrue();
        assertThat(count("sms_messages WHERE stop_reason='HANDOVER_ENDED'")).isEqualTo(3);
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    private int count(String from) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + from, Integer.class);
    }
}
