package com.lifekit.backend.sms;

import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.handover.end.service.HandoverEndException;
import com.lifekit.backend.handover.end.service.HandoverEndService;
import com.lifekit.backend.handover.start.dto.StartInput;
import com.lifekit.backend.handover.start.service.HandoverStartService;
import com.lifekit.backend.handover.start.service.SnapshotCipher;
import com.lifekit.backend.handover.start.service.StartRateLimiter;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsDeliveryFailed;
import com.lifekit.backend.sms.service.SmsMessageService;
import java.util.List;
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
        "spring.datasource.url=jdbc:tc:mysql:8.4:///end_sms",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@RecordApplicationEvents
@Sql("/sms/start.sql")
class HandoverEndSmsIntegrationTest {

    @Autowired HandoverStartService starts;
    @Autowired HandoverEndService ends;
    @Autowired SmsMessageService sms;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationEvents events;
    @MockitoBean StartRateLimiter limiter;
    @MockitoBean SnapshotCipher cipher;

    private final String key = UUID.randomUUID().toString();
    private String handover;
    private List<Long> ids;

    @BeforeEach
    void prepare() {
        jdbc.update("UPDATE task_share_settings SET share_until = UTC_TIMESTAMP(6) + INTERVAL 1 DAY");
        when(cipher.reencrypt(anyLong(), any(), anyString())).thenReturn(new SnapshotCipher.Encrypted("label", "value"));
        handover = starts.start(2, "dl_A", UUID.randomUUID().toString(),
                new StartInput(3, List.of("tk_31", "tk_32", "tk_33"))).handoverId();
        ids = sms.dueIds(10);
        assertThat(ids).hasSize(3);
    }

    @Test
    void endStopsOnlyTargetQueueAndPreservesDispatchHistoryOnReplay() {
        sms.dispatch(ids.get(0), (attempt, task, phone, token) -> new SmsSender.Rejected(TEMPORARY));
        sms.dispatch(ids.get(1), (attempt, task, phone, token) -> new SmsSender.Accepted(attempt.providerKey()));
        jdbc.update("""
                INSERT INTO handovers (public_id, owner_id, initiated_by, handover_type, situation)
                VALUES ('ho_other', 3, 3, 'SELF', 'EMERGENCY')
                """);
        jdbc.update("""
                INSERT INTO handover_recipients (handover_id, contact_id, recipient_name, recipient_phone_number)
                SELECT id, 22, 'other', 'dummy' FROM handovers WHERE owner_id=3
                """);
        jdbc.update("""
                INSERT INTO handover_tasks (public_id, handover_recipient_id, task_template_id, title, share_until)
                SELECT 'rq_other', id, 34, 'other', UTC_TIMESTAMP(6) + INTERVAL 1 DAY
                FROM handover_recipients WHERE contact_id=22
                """);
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
