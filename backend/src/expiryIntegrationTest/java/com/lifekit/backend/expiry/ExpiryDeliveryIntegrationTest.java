package com.lifekit.backend.expiry;

import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;
import static org.assertj.core.api.Assertions.*;

import com.lifekit.backend.expiry.scheduler.ShareExpiryProcessor;
import com.lifekit.backend.expiry.service.ShareExpiryService;
import com.lifekit.backend.sms.entity.SmsMessage.StopReason;
import com.lifekit.backend.sms.repository.SmsMessageRepository;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsDeliveryFailed;
import com.lifekit.backend.sms.service.SmsMessageService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import com.lifekit.backend.tasklink.service.TaskLinkException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.context.jdbc.Sql;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///expiry_delivery",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@RecordApplicationEvents
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/expiry/references.sql", "file:db/pending/create_task_access_tokens.sql", "file:db/pending/create_sms_messages.sql"})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        "ALTER TABLE handovers ADD owner_id BIGINT DEFAULT 1, ADD initiated_by BIGINT DEFAULT 1, ADD delegation_id BIGINT",
        "ALTER TABLE handover_recipients ADD recipient_phone_number VARCHAR(20) DEFAULT 'dummy'",
        "CREATE TABLE delegations (id BIGINT PRIMARY KEY, owner_id BIGINT, delegate_id BIGINT, status VARCHAR(20))"
})
class ExpiryDeliveryIntegrationTest {

    @Autowired JdbcTemplate jdbc;
    @Autowired ShareExpiryProcessor processor;
    @Autowired ShareExpiryService expiry;
    @Autowired SmsMessageService sms;
    @Autowired SmsMessageRepository messages;
    @Autowired TaskAccessTokenService tokens;
    @Autowired ApplicationEvents events;

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM sms_messages");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        for (int id = 1; id <= 3; id++) {
            jdbc.update("""
                    INSERT INTO handover_tasks (id, handover_recipient_id, status, share_until)
                    VALUES (?, 1, 'PENDING', UTC_TIMESTAMP(6) + INTERVAL 1 DAY)
                    """, id);
        }
    }

    private void moveShareDeadlineToPast(long taskId) {
        jdbc.update("UPDATE handover_tasks SET share_until=UTC_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE id=?", taskId);
    }

    private void expire(long taskId) {
        moveShareDeadlineToPast(taskId);
        processor.expireTasks(expiry.currentPolicy());
    }

    private IssuedToken send(long taskId) {
        var issued = new AtomicReference<IssuedToken>();
        assertThat(sms.dispatch(sms.enqueue(taskId, "dummy"), (attempt, task, phone, token) -> {
            issued.set(token);
            return new SmsSender.Accepted(attempt.providerKey());
        })).isTrue();
        return issued.get();
    }

    @Test
    void expiresOnlyOneLinkEvenForTheSameRecipient() {
        var first = send(1);
        var second = send(2);
        expire(1);
        assertThatThrownBy(() -> tokens.resolveTaskId(first.forDelivery())).isInstanceOfSatisfying(TaskLinkException.class,
                error -> assertThat(error.getCode()).isEqualTo(TaskLinkException.Code.ACCESS_ENDED));
        assertThat(tokens.resolveTaskId(second.forDelivery())).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT handover_task_id FROM task_access_tokens WHERE revoked_at IS NOT NULL",
                Long.class)).containsExactly(1L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sms_messages WHERE status='SENT'", Integer.class)).isEqualTo(2);
    }

    @Test
    void stopsInitialAndRetryReservationsWithoutFailureNotification() {
        long initial = sms.enqueue(1, "dummy");
        long retry = sms.enqueue(2, "dummy");
        long active = sms.enqueue(3, "dummy");
        sms.dispatch(retry, (attempt, task, phone, token) -> new SmsSender.Rejected(TEMPORARY));
        expire(1);
        expire(2);
        assertThat(sms.dueIds(10)).containsExactly(active);
        for (long id : new long[]{initial, retry}) {
            assertThat(messages.findById(id).orElseThrow().getStopReason()).isEqualTo(StopReason.SHARE_EXPIRED);
            assertThat(sms.dispatch(id, (attempt, task, phone, token) -> { throw new AssertionError(); })).isFalse();
        }
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    @Test
    void keepsConfirmationAndCleansUpOnlyLateRetry() {
        long first = sms.enqueue(1, "dummy");
        long second = sms.enqueue(2, "dummy");
        SmsSender uncertain = (attempt, task, phone, token) -> new SmsSender.Rejected(UNKNOWN);
        sms.dispatch(first, uncertain);
        sms.dispatch(second, uncertain);
        expire(1);
        expire(2);
        assertThat(sms.confirm(new SmsSender.Attempt(first, 1), key -> new SmsSender.Accepted(key.providerKey()))).isTrue();
        assertThat(sms.confirm(new SmsSender.Attempt(second, 1), key -> new SmsSender.Rejected(TEMPORARY))).isTrue();
        processor.expireTasks(expiry.currentPolicy());
        assertThat(messages.findById(first).orElseThrow().getSentAt()).isNotNull();
        assertThat(messages.findById(second).orElseThrow().getStopReason()).isEqualTo(StopReason.SHARE_EXPIRED);
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    @Test
    void dispatchGuardBlocksLateRetryEvenBeforeNextExpirySweep() {
        long id = sms.enqueue(1, "dummy");
        assertThat(sms.dispatch(id, (attempt, task, phone, token) ->
                new SmsSender.Rejected(TEMPORARY))).isTrue();
        assertThat(messages.findById(id).orElseThrow().getNextRetryAt()).isNotNull();

        // 재시도 예약 후 공유 기한만 지났다. 만료 처리기보다 발송기가 먼저 실행되는 상황이다.
        moveShareDeadlineToPast(1);
        assertThat(jdbc.update("UPDATE sms_messages SET next_retry_at=UTC_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE id=?", id))
                .isEqualTo(1);
        assertThat(sms.dispatch(id, (attempt, task, phone, token) -> { throw new AssertionError(); })).isFalse();
        var stopped = messages.findById(id).orElseThrow();
        assertThat(stopped.getStopReason()).isEqualTo(StopReason.SHARE_EXPIRED);
        assertThat(stopped.getNextRetryAt()).isNull();
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }
}
