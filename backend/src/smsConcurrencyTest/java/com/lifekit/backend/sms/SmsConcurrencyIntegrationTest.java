package com.lifekit.backend.sms;

import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;
import static com.lifekit.backend.sms.entity.SmsMessage.StopReason.HANDOVER_ENDED;
import static org.assertj.core.api.Assertions.assertThat;

import com.lifekit.backend.expiry.scheduler.ShareExpiryProcessor;
import com.lifekit.backend.expiry.service.ShareExpiryService;
import com.lifekit.backend.handover.end.service.HandoverEndService;
import com.lifekit.backend.sms.entity.SmsDeliveryStatus;
import com.lifekit.backend.sms.entity.SmsMessage.StopReason;
import com.lifekit.backend.sms.repository.SmsMessageRepository;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsMessageService;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = {
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///sms_concurrency",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.flyway.locations=classpath:db/migration,classpath:db/backend-b"
})
class SmsConcurrencyIntegrationTest {

    @Autowired JdbcTemplate db;
    @Autowired SmsMessageService sms;
    @Autowired SmsMessageRepository messages;
    @Autowired HandoverEndService end;
    @Autowired ShareExpiryProcessor processor;
    @Autowired ShareExpiryService expiry;

    @ParameterizedTest
    @CsvSource({"1,HANDOVER_ENDED", "2,SHARE_EXPIRED"})
    void stoppedReservationCannotBeSent(long task, StopReason reason) {
        long id = reserve(task);
        stop(task, reason);
        assertStopped(id, reason);
    }

    @ParameterizedTest
    @CsvSource({"3,HANDOVER_ENDED,false,false", "4,SHARE_EXPIRED,false,false",
            "5,HANDOVER_ENDED,true,false", "6,SHARE_EXPIRED,true,false",
            "9,HANDOVER_ENDED,false,true", "10,SHARE_EXPIRED,false,true"})
    void stopWhileProviderIsResponding(long task, StopReason reason, boolean accepted, boolean retry) throws Exception {
        long id = reserve(task);
        if (retry) {
            assertThat(sms.dispatch(id, (a, t, p, k) -> new SmsSender.Rejected(TEMPORARY))).isTrue();
            db.update("UPDATE sms_messages SET next_retry_at=UTC_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE id=?", id);
        }
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        // 제공자 호출 중에 실제 종료·만료 트랜잭션이 커밋돼야 한다. sleep으로 실행 순서를 추측하지 않는다.
        try (var pool = Executors.newFixedThreadPool(2)) {
            var sending = pool.submit(() -> sms.dispatch(id, (attempt, target, phone, token) -> {
                assertThat(attempt.number()).isEqualTo(retry ? 2 : 1);
                entered.countDown();
                try {
                    if (!resume.await(20, TimeUnit.SECONDS)) throw new AssertionError("발송 응답 대기 초과");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                return accepted ? new SmsSender.Accepted(attempt.providerKey()) : new SmsSender.Rejected(TEMPORARY);
            }));
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                pool.submit(() -> stop(task, reason)).get(10, TimeUnit.SECONDS);
                assertRevoked(task, retry ? 2 : 1);
            } finally {
                resume.countDown();
            }
            assertThat(sending.get(10, TimeUnit.SECONDS)).isTrue();
        }
        assertRevoked(task, retry ? 2 : 1);
        if (accepted) {
            assertThat(messages.findById(id).orElseThrow().getStatus()).isEqualTo(SmsDeliveryStatus.SENT);
        } else {
            assertStopped(id, reason);
        }
    }

    @ParameterizedTest
    @CsvSource({"7,HANDOVER_ENDED", "8,SHARE_EXPIRED"})
    void lateReceiptCannotRestartRetries(long task, StopReason reason) {
        long id = reserve(task);
        assertThat(sms.dispatch(id, (attempt, target, phone, token) -> new SmsSender.Rejected(UNKNOWN))).isTrue();
        stop(task, reason);
        assertRevoked(task, 1);
        assertThat(sms.confirm(new SmsSender.Attempt(id, 1), key -> new SmsSender.Rejected(TEMPORARY))).isTrue();
        assertStopped(id, reason);
    }

    private void assertStopped(long id, StopReason reason) {
        var message = messages.findById(id).orElseThrow();
        assertThat(message.getNextRetryAt()).isNull();
        assertThat(message.getStopReason()).isEqualTo(reason);
        assertThat(sms.dispatch(id, (a, t, p, k) -> { throw new AssertionError("중단 후 발송"); })).isFalse();
    }

    private void assertRevoked(long task, int attempts) {
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM task_access_tokens WHERE handover_task_id=? AND revoked_at IS NOT NULL
                """, Integer.class, task)).isEqualTo(attempts);
    }

    private void stop(long task, StopReason reason) {
        if (reason == HANDOVER_ENDED) {
            end.end(task, "ho_" + task, UUID.randomUUID().toString());
        } else {
            db.update("UPDATE handover_tasks SET share_until=UTC_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE id=?", task);
            processor.expireTasks(expiry.currentPolicy());
        }
    }

    private long reserve(long id) {
        db.update("""
                INSERT INTO users(id, public_id, name, phone_number, account_type, created_at, updated_at)
                VALUES (?, ?, 'owner', ?, 'GENERAL', NOW(), NOW())
                """, id, "user_" + id, "dummy-" + id);
        db.update("INSERT INTO contacts(id, user_id, name, phone_number) VALUES (?, ?, 'recipient', 'dummy')", id, id);
        db.update("""
                INSERT INTO task_templates(id, public_id, user_id, contact_id, category, title)
                VALUES (?, ?, ?, ?, 'HOME', '업무')
                """, id, "tk_" + id, id, id);
        db.update("""
                INSERT INTO handovers(id, public_id, owner_id, initiated_by, handover_type, situation)
                VALUES (?, ?, ?, ?, 'SELF', 'OTHER')
                """, id, "ho_" + id, id, id);
        db.update("""
                INSERT INTO handover_recipients(id, handover_id, contact_id, recipient_name, recipient_phone_number)
                VALUES (?, ?, ?, 'recipient', 'dummy')
                """, id, id, id);
        db.update("""
                INSERT INTO handover_tasks(id, public_id, handover_recipient_id, task_template_id, title, share_until)
                VALUES (?, ?, ?, ?, '업무', UTC_TIMESTAMP(6) + INTERVAL 1 DAY)
                """, id, "rq_" + id, id, id);
        return sms.enqueue(id, "dummy");
    }
}
