package com.lifekit.backend.notification.service;

import static com.lifekit.backend.notification.entity.NotificationType.*;
import static com.lifekit.backend.notification.event.NotificationEvent.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.lifekit.backend.decision.service.TaskRejectionNotifier;
import com.lifekit.backend.expiry.service.ExpiryReminderWriter;
import com.lifekit.backend.notification.dto.NotificationSettings;
import com.lifekit.backend.notification.dto.Notifications;
import com.lifekit.backend.sms.service.SmsDeliveryFailed;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/notification/references.sql", "/db/migration/V15__create_notification_settings.sql",
        "/db/migration/V16__create_notifications.sql"
})
class NotificationEventHandlerTest {

    private static final LocalDateTime TODAY_END = LocalDateTime.of(2027, 1, 24, 15, 0);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.flyway.locations", () -> "classpath:db/migration");
        // 이 격리 테스트는 V3 이후의 참조 테이블을 전용 SQL로 구성한다.
        properties.add("spring.flyway.target", () -> "3");
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///notification_events");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired NotificationService service;
    @Autowired ExpiryReminderWriter reminders;
    @Autowired TaskRejectionNotifier rejections;
    @Autowired ApplicationEventPublisher events;
    @Autowired PlatformTransactionManager manager;
    @MockitoBean Clock clock;

    @BeforeEach
    void prepare() {
        when(clock.instant()).thenReturn(TODAY_END.minusHours(15).toInstant(ZoneOffset.UTC));
        jdbc.update("DELETE FROM notifications");
        jdbc.update("DELETE FROM notification_settings");
        jdbc.update("DELETE FROM delegations");
        jdbc.update("DELETE FROM handovers");
        jdbc.update("DELETE FROM handover_recipients");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("DELETE FROM task_templates");
        jdbc.update("DELETE FROM task_share_settings");
        jdbc.update("DELETE FROM sms_messages");
        jdbc.update("DELETE FROM users");
        jdbc.update("""
                INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
                VALUES (1, 'u_a', '회원A', 'dummy-a', 'GENERAL', NOW(), NOW()),
                       (2, 'u_b', '회원B', 'dummy-b', 'GENERAL', NOW(), NOW())
                """);
        jdbc.update("INSERT INTO delegations VALUES (3, 'dl_example', 1, 2, 'PENDING')");
        jdbc.update("INSERT INTO handovers VALUES (4, 'ho_example', 1)");
        jdbc.update("INSERT INTO task_templates VALUES (5, 'tk_example', 1, NULL), (10, 'tk_second', 1, NULL)");
        jdbc.update("INSERT INTO task_share_settings VALUES (5, ?, NULL)", TODAY_END);
        jdbc.update("INSERT INTO handover_recipients VALUES (6, 4)");
        jdbc.update("INSERT INTO handover_tasks VALUES (7, 6, 5, 'REJECTED'), (8, 6, 10, 'PENDING')");
        jdbc.update("INSERT INTO sms_messages VALUES (9, 8, 'FAILED', 'PERMANENT', NULL)");
    }

    @Test
    void invitationGoesToDelegateAndResultToOwnerRegardlessOfHandoverSetting() {
        jdbc.update("INSERT INTO notification_settings (user_id, handover_enabled) VALUES (1, FALSE), (2, FALSE)");
        events.publishEvent(new DelegationInvited(3));
        events.publishEvent(new DelegationAccepted(3));
        assertThat(service.inbox(1).items()).isEmpty();
        jdbc.update("UPDATE delegations SET status = 'ACTIVE'");
        events.publishEvent(new DelegationAccepted(3));
        events.publishEvent(new DelegationRejected(3));
        assertThat(service.inbox(2).items()).singleElement().satisfies(item -> {
            assertThat(item.type()).isEqualTo(DELEGATION_INVITED);
            assertThat(item.delegationId()).isEqualTo("dl_example");
            assertThat(item.handoverId()).isNull();
        });
        assertThat(service.inbox(1).items()).singleElement().satisfies(item -> {
            assertThat(item.type()).isEqualTo(DELEGATION_ACCEPTED);
            assertThat(item.delegationId()).isEqualTo("dl_example");
        });
    }

    @Test
    void cancelledVerificationIgnoresLateCompletion() {
        jdbc.update("UPDATE delegations SET status='PENDING_VERIFICATION' WHERE id=3");
        events.publishEvent(new DelegationAccepted(3));
        jdbc.update("UPDATE delegations SET status='REVOKED' WHERE id=3");
        events.publishEvent(new DelegationAccepted(3));
        events.publishEvent(new DelegationRejected(3));
        assertThat(service.inbox(1).items()).isEmpty();
        assertThat(service.inbox(2).items()).isEmpty();
    }

    @Test
    void activationAndNotificationRollBackTogetherAndCanBeRetried() {
        jdbc.update("UPDATE delegations SET status='PENDING_VERIFICATION' WHERE id=3");
        var tx = new TransactionTemplate(manager);
        tx.executeWithoutResult(status -> {
            activateAfterVerification();
            assertThat(service.inbox(1).items()).hasSize(1);
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT status FROM delegations WHERE id=3", String.class))
                .isEqualTo("PENDING_VERIFICATION");
        assertThat(service.inbox(1).items()).isEmpty();

        tx.executeWithoutResult(status -> activateAfterVerification());
        assertThat(service.inbox(1).items()).extracting(Notifications.Item::type)
                .containsExactly(DELEGATION_ACCEPTED);
    }

    private void activateAfterVerification() {
        // #20 연동 전 DEL-06의 상태 변경과 동기 이벤트 발행을 같은 트랜잭션에서 재현한다.
        assertThat(jdbc.update("""
                UPDATE delegations SET status='ACTIVE' WHERE id=3 AND status='PENDING_VERIFICATION'
                """)).isOne();
        events.publishEvent(new DelegationAccepted(3));
    }

    @Test
    void concurrentCompletionIsUniquePerConnection() throws Exception {
        // 선인증된 대리인은 DEL-03 수락 직후 바로 ACTIVE가 된다.
        jdbc.update("UPDATE delegations SET status='ACTIVE' WHERE id=3");
        publishTwiceConcurrently(new DelegationAccepted(3));
        assertThat(service.inbox(1).items()).hasSize(1);
        jdbc.update("UPDATE delegations SET status='REVOKED' WHERE id=3");
        jdbc.update("INSERT INTO delegations VALUES (11, 'dl_next', 1, 2, 'ACTIVE')");
        events.publishEvent(new DelegationAccepted(11));
        assertThat(service.inbox(1).items()).extracting(Notifications.Item::delegationId)
                .containsExactlyInAnyOrder("dl_example", "dl_next");
        assertThat(service.inbox(2).items()).isEmpty();
    }

    @Test
    void distinguishesDelegationRejectionFromTaskRejectionAndPreservesReadState() {
        jdbc.update("UPDATE delegations SET status = 'REJECTED'");
        events.publishEvent(new DelegationRejected(3));
        events.publishEvent(new TaskRejected(7));
        events.publishEvent(new TaskRejected(8));
        var items = service.inbox(1).items();
        assertThat(items).extracting(Notifications.Item::type).containsExactly(TASK_REJECTED, DELEGATION_REJECTED);
        var task = items.getFirst();
        assertThat(task.handoverId()).isEqualTo("ho_example");
        assertThat(task.taskId()).isEqualTo("tk_example");
        assertThat(task.delegationId()).isNull();
        assertThat(items.getLast().delegationId()).isEqualTo("dl_example");
        service.markRead(1, task.notificationId());
        events.publishEvent(new TaskRejected(7));
        assertThat(service.inbox(1).items()).hasSize(2);
        assertThat(service.inbox(1).items().getFirst().read()).isTrue();
        assertThat(service.inbox(2).items()).isEmpty();
    }

    @Test
    void rejectionsAreIndependentForTwoTasksAssignedToOneRecipient() {
        jdbc.update("UPDATE handover_tasks SET status = 'REJECTED' WHERE id = 8");
        events.publishEvent(new TaskRejected(7));
        events.publishEvent(new TaskRejected(8));
        events.publishEvent(new TaskRejected(7));
        assertThat(service.inbox(1).items()).extracting(Notifications.Item::taskId)
                .containsExactlyInAnyOrder("tk_example", "tk_second");
    }

    @Test
    void rejectionRequiresTheDecisionTransaction() {
        assertThatThrownBy(() -> rejections.notifyOwner(7))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(service.inbox(1).items()).isEmpty();
    }

    @Test
    void rejectionAndOwnerNotificationRollBackAndRetryTogether() {
        var tx = new TransactionTemplate(manager);
        var reject = "UPDATE handover_tasks SET status = 'REJECTED' WHERE id = 8 AND status = 'PENDING'";
        tx.executeWithoutResult(status -> {
            assertThat(jdbc.update(reject)).isOne();
            rejections.notifyOwner(8);
            assertThat(service.inbox(1).items()).hasSize(1);
            status.setRollbackOnly();
        });
        assertThat(service.inbox(1).items()).isEmpty();
        tx.executeWithoutResult(status -> {
            assertThat(jdbc.update(reject)).isOne();
            rejections.notifyOwner(8);
        });
        var first = service.inbox(1).items().getFirst();
        service.markRead(1, first.notificationId());
        tx.executeWithoutResult(status -> rejections.notifyOwner(8));
        assertThat(service.inbox(1).items()).singleElement().satisfies(item -> {
            assertThat(item.type()).isEqualTo(TASK_REJECTED);
            assertThat(item.handoverId()).isEqualTo("ho_example");
            assertThat(item.taskId()).isEqualTo("tk_second");
            assertThat(item.notificationId()).isEqualTo(first.notificationId());
            assertThat(item.read()).isTrue();
        });
        assertThat(service.inbox(2).items()).isEmpty();
    }

    @Test
    void disabledHandoverNotificationsDoNotPreventRejection() {
        jdbc.update("INSERT INTO notification_settings (user_id, handover_enabled) VALUES (1, FALSE)");
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            jdbc.update("UPDATE handover_tasks SET status = 'REJECTED' WHERE id = 8");
            rejections.notifyOwner(8);
        });
        assertThat(jdbc.queryForObject("SELECT status FROM handover_tasks WHERE id = 8", String.class))
                .isEqualTo("REJECTED");
        assertThat(service.inbox(1).items()).isEmpty();
    }

    @Test
    void onlyFinalProviderFailureForMatchingTaskIsNotified() {
        events.publishEvent(new SmsDeliveryFailed(9, 7));
        jdbc.update("UPDATE sms_messages SET status = 'QUEUED', failure_code = 'TEMPORARY'");
        events.publishEvent(new SmsDeliveryFailed(9, 8));
        jdbc.update("UPDATE sms_messages SET failure_code = 'UNKNOWN'");
        events.publishEvent(new SmsDeliveryFailed(9, 8));
        jdbc.update("UPDATE sms_messages SET status = 'FAILED', failure_code = NULL, stop_reason = 'SHARE_EXPIRED'");
        events.publishEvent(new SmsDeliveryFailed(9, 8));
        assertThat(service.inbox(1).items()).isEmpty();
        jdbc.update("UPDATE sms_messages SET failure_code = 'TEMPORARY', stop_reason = NULL");
        events.publishEvent(new SmsDeliveryFailed(9, 8));
        assertThat(service.inbox(1).items()).singleElement().satisfies(item -> {
            assertThat(item.type()).isEqualTo(DELIVERY_FAILED);
            assertThat(item.handoverId()).isEqualTo("ho_example");
            assertThat(item.taskId()).isEqualTo("tk_second");
        });
    }

    @Test
    void checksEachSubscriptionSeparately() {
        service.saveSettings(1, new NotificationSettings(false, true));
        events.publishEvent(new TaskRejected(7));
        events.publishEvent(new SmsDeliveryFailed(9, 8));
        events.publishEvent(new ExpiringSoon(5, TODAY_END));
        assertThat(service.inbox(1).items()).extracting(Notifications.Item::type).containsExactly(EXPIRING_SOON);
        service.saveSettings(1, new NotificationSettings(true, false));
        jdbc.update("UPDATE task_share_settings SET share_until = ?", TODAY_END.plusDays(1));
        events.publishEvent(new ExpiringSoon(5, TODAY_END.plusDays(1)));
        events.publishEvent(new SmsDeliveryFailed(9, 8));
        assertThat(service.inbox(1).items()).extracting(Notifications.Item::type)
                .containsExactly(DELIVERY_FAILED, EXPIRING_SOON);
    }

    @Test
    void expiryUsesKoreanDateAndOnlyCurrentDeadline() {
        var today = new ExpiringSoon(5, TODAY_END);
        var later = new ExpiringSoon(5, TODAY_END.plusDays(7));
        events.publishEvent(later);
        assertThat(service.inbox(1).items()).isEmpty();
        events.publishEvent(today);
        events.publishEvent(today);
        jdbc.update("UPDATE task_share_settings SET share_until = ?", later.shareUntilUtc());
        events.publishEvent(later);
        var items = service.inbox(1).items();
        assertThat(items).hasSize(2);
        assertThat(items.getFirst().message()).contains("7일");
        assertThat(items.getFirst().taskId()).isEqualTo("tk_example");
        assertThat(items.getLast().message()).contains("오늘");
    }

    @Test
    void reminderRequiresTheCallerTransaction() {
        assertThatThrownBy(() -> reminders.saveOnce("expiry:5:" + TODAY_END, 1, 5, "예고"))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(service.inbox(1).items()).isEmpty();
    }

    @Test
    void schedulerAndEventShareOneReadNotificationPerDeadline() {
        var tx = new TransactionTemplate(manager);
        var key = "expiry:5:" + TODAY_END;
        tx.executeWithoutResult(status -> reminders.saveOnce(key, 1, 5, "오늘 업무 공유가 종료됩니다."));
        var first = service.inbox(1).items().getFirst();
        service.markRead(1, first.notificationId());
        events.publishEvent(new ExpiringSoon(5, TODAY_END));
        tx.executeWithoutResult(status -> reminders.saveOnce(key, 1, 5, "재시도"));
        assertThat(service.inbox(1).items()).singleElement().satisfies(item -> {
            assertThat(item.notificationId()).isEqualTo(first.notificationId());
            assertThat(item.read()).isTrue();
            assertThat(item.type()).isEqualTo(EXPIRING_SOON);
            assertThat(item.taskId()).isEqualTo("tk_example");
            assertThat(item.message()).isEqualTo("오늘 업무 공유가 종료됩니다.");
        });
        assertThat(service.inbox(2).items()).isEmpty();
    }

    @Test
    void reminderAndTimestampRollBackTogetherAndRetryOnce() {
        var tx = new TransactionTemplate(manager);
        var key = "expiry:5:" + TODAY_END;
        var mark = "UPDATE task_share_settings SET expiry_notified_at = NOW() WHERE task_template_id = 5";
        var count = "SELECT COUNT(*) FROM task_share_settings WHERE expiry_notified_at IS NOT NULL";
        tx.executeWithoutResult(status -> {
            reminders.saveOnce(key, 1, 5, "예고");
            assertThat(jdbc.update(mark)).isOne();
            assertThat(service.inbox(1).items()).hasSize(1);
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject(count, Integer.class)).isZero();
        assertThat(service.inbox(1).items()).isEmpty();
        tx.executeWithoutResult(status -> {
            reminders.saveOnce(key, 1, 5, "예고");
            assertThat(jdbc.update(mark)).isOne();
        });
        assertThat(jdbc.queryForObject(count, Integer.class)).isOne();
        assertThat(service.inbox(1).items()).hasSize(1);
    }

    @Test
    void skipsDeletedAlreadyNotifiedOrExpiredTask() {
        var event = new ExpiringSoon(5, TODAY_END);
        jdbc.update("UPDATE task_templates SET deleted_at = NOW()");
        events.publishEvent(event);
        jdbc.update("UPDATE task_templates SET deleted_at = NULL");
        jdbc.update("UPDATE task_share_settings SET expiry_notified_at = NOW()");
        events.publishEvent(event);
        jdbc.update("UPDATE task_share_settings SET expiry_notified_at = NULL");
        when(clock.instant()).thenReturn(TODAY_END.toInstant(ZoneOffset.UTC));
        events.publishEvent(event);
        assertThat(service.inbox(1).items()).isEmpty();
    }

    @Test
    void rollsBackWithSourceTransaction() {
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            events.publishEvent(new DelegationInvited(3));
            assertThat(service.inbox(2).items()).hasSize(1);
            tx.setRollbackOnly();
        });
        assertThat(service.inbox(2).items()).isEmpty();
    }

    @Test
    void deliveryFailureRollsBackWithSmsAndCanBeRetried() {
        jdbc.update("UPDATE sms_messages SET status = 'QUEUED', failure_code = NULL WHERE id = 9");
        var failure = new SmsDeliveryFailed(9, 8);
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            jdbc.update("UPDATE sms_messages SET status = 'FAILED', failure_code = 'PERMANENT' WHERE id = 9");
            events.publishEvent(failure);
            assertThat(service.inbox(1).items()).hasSize(1);
            tx.setRollbackOnly();
        });

        events.publishEvent(failure);
        assertThat(service.inbox(1).items()).isEmpty();
        jdbc.update("UPDATE sms_messages SET status = 'FAILED', failure_code = 'PERMANENT' WHERE id = 9");
        events.publishEvent(failure);
        assertThat(service.inbox(1).items()).extracting(Notifications.Item::type).containsExactly(DELIVERY_FAILED);
    }

    @Test
    void duplicateFailureKeepsReadStateAndOtherTaskHasSeparateNotification() {
        jdbc.update("UPDATE handover_tasks SET status = 'PENDING' WHERE id = 7");
        jdbc.update("INSERT INTO sms_messages VALUES (11, 7, 'FAILED', 'TEMPORARY', NULL)");
        var failure = new SmsDeliveryFailed(9, 8);
        events.publishEvent(failure);
        var original = service.inbox(1).items().getFirst();
        service.markRead(1, original.notificationId());
        events.publishEvent(failure);
        events.publishEvent(new SmsDeliveryFailed(11, 7));

        var items = service.inbox(1).items();
        assertThat(items).hasSize(2).allMatch(item -> item.type() == DELIVERY_FAILED);
        assertThat(items).filteredOn(Notifications.Item::read).singleElement().satisfies(item -> {
            assertThat(item.notificationId()).isEqualTo(original.notificationId());
            assertThat(item.taskId()).isEqualTo("tk_second");
        });
        assertThat(items).filteredOn(item -> !item.read()).extracting(Notifications.Item::taskId)
                .containsExactly("tk_example");
        assertThat(service.inbox(2).items()).isEmpty();
    }

    @Test
    void concurrentDuplicateDeliveryCreatesOneNotification() throws Exception {
        publishTwiceConcurrently(new SmsDeliveryFailed(9, 8));
        assertThat(service.inbox(1).items()).hasSize(1);
    }

    private void publishTwiceConcurrently(Object event) throws Exception {
        var start = new CountDownLatch(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Void> send = () -> {
                start.countDown();
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                events.publishEvent(event);
                return null;
            };
            var a = pool.submit(send);
            var b = pool.submit(send);
            a.get(15, TimeUnit.SECONDS);
            b.get(15, TimeUnit.SECONDS);
        }
    }
}
