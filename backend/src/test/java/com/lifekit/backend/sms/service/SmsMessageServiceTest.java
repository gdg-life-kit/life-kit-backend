package com.lifekit.backend.sms.service;

import static com.lifekit.backend.sms.entity.SmsDeliveryStatus.*;
import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import com.lifekit.backend.handover.end.service.EndSmsStopper;
import com.lifekit.backend.handover.start.service.TaskSmsQueue;
import com.lifekit.backend.sms.entity.SmsMessage.StopReason;
import com.lifekit.backend.sms.repository.SmsMessageRepository;
import com.lifekit.backend.sms.scheduler.SmsConfirmationScheduler;
import com.lifekit.backend.sms.scheduler.SmsDispatchScheduler;
import com.lifekit.backend.sms.sender.LocalSmsSender;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.tasklink.service.SmsTokenTestConfiguration;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskLinkException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(SmsTokenTestConfiguration.class)
@ActiveProfiles("test")
@RecordApplicationEvents
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/sms/references.sql")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "file:db/pending/create_task_access_tokens.sql", "file:db/pending/create_sms_messages.sql"})
class SmsMessageServiceTest {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        // 회원 테스트 DB와 분리된 이 컨테이너는 아래 @Sql로 문자 테이블을 만든다.
        properties.add("spring.flyway.locations", () -> "classpath:db/migration");
        // 이 격리 테스트는 V3 이후의 참조 테이블을 전용 SQL로 구성한다.
        properties.add("spring.flyway.target", () -> "3");
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///sms");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired EndSmsStopper stopper;
    @Autowired TaskSmsQueue queue;
    @Autowired SmsMessageService service;
    @Autowired SmsMessageRepository repository;
    @Autowired TaskAccessTokenService tokens;
    @Autowired LocalSmsSender local;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @Autowired ApplicationEvents events;
    @MockitoBean Clock clock;
    @MockitoSpyBean JdbcSmsDispatchGuard guard;

    private static final Instant START = Instant.parse("2026-12-20T00:00:00Z");

    private static final FileSystemResource SETTINGS = new FileSystemResource("db/pending/create_notification_settings.sql");
    private static final FileSystemResource NOTIFICATIONS = new FileSystemResource("db/pending/create_notifications.sql");
    private static final boolean WITH_NOTIFICATIONS = SETTINGS.exists() || NOTIFICATIONS.exists();

    @BeforeAll
    static void prepareNotifications(@Autowired DataSource dataSource) {
        // #32 단독 실행에는 #27이 없다. 통합 시에는 두 DDL을 모두 적용해 누락도 검출한다.
        if (WITH_NOTIFICATIONS) {
            new ResourceDatabasePopulator(new ClassPathResource("sms/notification-references.sql"),
                    SETTINGS, NOTIFICATIONS).execute(dataSource);
        }
    }

    @BeforeEach
    void resetFixtures() {
        when(clock.instant()).thenReturn(START);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        if (WITH_NOTIFICATIONS) {
            jdbc.update("DELETE FROM notifications");
            jdbc.update("DELETE FROM notification_settings");
        }
        jdbc.update("DELETE FROM sms_messages");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("UPDATE handovers SET status = 'ACTIVE'");
        jdbc.update("UPDATE delegations SET status = 'ACTIVE'");
        jdbc.update("""
                UPDATE handover_tasks SET status = 'PENDING', access_revoked_at = NULL,
                share_until = '2026-12-21 00:00:00'
                """);
    }

    @Test
    void handoverQueueRequiresAnExistingTransaction() {
        assertThatThrownBy(() -> queue.enqueue(1, "dummy-a"))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(service.dueIds(10)).isEmpty();
    }

    @Test
    void handoverQueueCommitsOneReservationPerTaskWithoutIssuingLinks() {
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            queue.enqueue(1, "dummy-a");
            queue.enqueue(2, "dummy-a");
        });
        assertThat(service.dueIds(10)).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_access_tokens", Integer.class)).isZero();
    }

    @Test
    void duplicateReservationRollsBackTheEntireBatch() {
        assertThatThrownBy(() -> new TransactionTemplate(manager).executeWithoutResult(tx -> {
            queue.enqueue(1, "dummy-a");
            queue.enqueue(1, "dummy-a");
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(service.dueIds(10)).isEmpty();
    }

    private void endHandover() {
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            jdbc.update("UPDATE handovers SET status='ENDED' WHERE id=1");
            stopper.stopPending(1, LocalDateTime.ofInstant(START, ZoneOffset.UTC));
        });
    }

    @Test
    void stoppingRequiresEndTransaction() {
        assertThatThrownBy(() -> stopper.stopPending(1, LocalDateTime.ofInstant(START, ZoneOffset.UTC)))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void lateTemporaryFailureCannotScheduleRetryAfterEnd() {
        long id = service.enqueue(1, "dummy-a");
        service.dispatch(id, (attempt, task, phone, token) -> {
            endHandover();
            return new SmsSender.Rejected(TEMPORARY);
        });
        assertThat(repository.findById(id).orElseThrow().getStopReason()).isEqualTo(StopReason.HANDOVER_ENDED);
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    @Test
    void lateTemporaryFailureAtDeadlineDoesNotQueueRetry() {
        long id = service.enqueue(1, "dummy-a");
        service.dispatch(id, (attempt, task, phone, token) -> {
            // 만료 배치가 아직 실행되지 않아도 기한에 도달한 업무는 재예약하지 않는다.
            when(clock.instant()).thenReturn(START.plusSeconds(86400));
            return new SmsSender.Rejected(TEMPORARY);
        });
        assertExpiredWithoutRetry(id);
    }

    @Test
    void lateReceiptAfterDeadlineDoesNotQueueRetry() {
        var attempt = loseResponse(1);
        when(clock.instant()).thenReturn(START.plusSeconds(86401));
        assertThat(service.confirm(attempt, key -> new SmsSender.Rejected(TEMPORARY))).isTrue();
        assertExpiredWithoutRetry(attempt.messageId());
    }

    private void assertExpiredWithoutRetry(long id) {
        var message = repository.findById(id).orElseThrow();
        assertThat(message.getStopReason()).isEqualTo(StopReason.SHARE_EXPIRED);
        assertThat(message.getNextRetryAt()).isNull();
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    @Test
    void endPreservesUnknownAttemptsButStopsRetryOnLateConfirmation() {
        var first = loseResponse(1);
        var second = loseResponse(2);
        endHandover();
        assertThat(service.confirm(first, key -> new SmsSender.Accepted(key.providerKey()))).isTrue();
        assertThat(service.confirm(second, key -> new SmsSender.Rejected(TEMPORARY))).isTrue();
        assertThat(repository.findById(first.messageId()).orElseThrow().getStatus()).isEqualTo(SENT);
        assertThat(repository.findById(second.messageId()).orElseThrow().getStopReason())
                .isEqualTo(StopReason.HANDOVER_ENDED);
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    private int activeTokens() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM task_access_tokens WHERE revoked_at IS NULL", Integer.class);
    }

    @Test
    void commitsOneScopedLinkPerTaskBeforeCallingSender() {
        for (long taskId : new long[]{1, 2}) {
            long id = service.enqueue(taskId, "dummy-a");
            assertThat(service.dispatch(id, (attempt, task, phone, token) -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                assertThat(token.toString()).isEqualTo("[REDACTED]");
                var access = tokens.resolve(token.forDelivery());
                assertThat(access.handoverTaskId()).isEqualTo(taskId);
                assertThat(repository.findById(id).orElseThrow().getAccessTokenId()).isEqualTo(access.tokenId());
                return new SmsSender.Accepted(attempt.providerKey());
            })).isTrue();
        }
        assertThat(activeTokens()).isEqualTo(2);
    }

    @Test
    void confirmedFailureRevokesTokenAndRetryIssuesNewOne() {
        long id = service.enqueue(1, "dummy-a");
        service.dispatch(id, (attempt, task, phone, token) -> new SmsSender.Rejected(TEMPORARY));
        assertThat(activeTokens()).isZero();
        when(clock.instant()).thenReturn(START.plusSeconds(60));
        assertThat(service.dispatch(id, local)).isTrue();
        assertThat(activeTokens()).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_access_tokens", Integer.class)).isEqualTo(2);
        assertThat(service.reconcile(new SmsSender.Attempt(id, 1), new SmsSender.Rejected(PERMANENT))).isFalse();
        assertThat(activeTokens()).isOne();
    }

    @Test
    void unknownAndAcceptedReceiptsKeepOriginalToken() {
        var attempt = loseResponse(1);
        var original = repository.findById(attempt.messageId()).orElseThrow().getAccessTokenId();
        assertThat(original).isNotNull();
        assertThat(service.confirm(attempt, ignored -> new SmsSender.Rejected(UNKNOWN))).isFalse();
        assertThat(activeTokens()).isOne();
        when(clock.instant()).thenReturn(START.plusSeconds(300));
        assertThat(service.confirm(attempt, ignored -> new SmsSender.Accepted("confirmed"))).isTrue();
        assertThat(repository.findById(attempt.messageId()).orElseThrow().getAccessTokenId()).isEqualTo(original);
        assertThat(activeTokens()).isOne();
    }

    @Test
    void confirmedRejectionOnlyRevokesTheAssociatedLink() {
        var first = loseResponse(1);
        var second = loseResponse(2);
        var replacement = tokens.issue(1, LocalDateTime.ofInstant(START.plusSeconds(86400), ZoneOffset.UTC));
        assertThat(service.confirm(first, ignored -> new SmsSender.Rejected(PERMANENT))).isTrue();
        assertThat(service.reconcile(second, new SmsSender.Rejected(TEMPORARY))).isTrue();
        assertThat(activeTokens()).isOne();
        assertThat(tokens.resolveTaskId(replacement.forDelivery())).isEqualTo(1);
    }

    @Test
    void failedTokenBindingRollsBackIssuanceAndDefersWithoutSending() {
        var original = tokens.issue(1, LocalDateTime.ofInstant(START.plusSeconds(86400), ZoneOffset.UTC));
        long id = service.enqueue(1, "dummy-a");
        // 테스트 DB에서 연결 저장만 거부해 커밋 실패를 재현한다.
        jdbc.execute("ALTER TABLE sms_messages ADD CONSTRAINT reject_binding CHECK (access_token_id IS NULL)");
        try {
            assertThatThrownBy(() -> service.dispatch(id, (attempt, task, phone, token) -> {
                throw new AssertionError();
            })).isInstanceOf(IllegalStateException.class);
        } finally {
            jdbc.execute("ALTER TABLE sms_messages DROP CHECK reject_binding");
        }
        assertThat(tokens.resolveTaskId(original.forDelivery())).isEqualTo(1);
        assertThat(repository.findById(id).orElseThrow().getRetryCount()).isZero();
        when(clock.instant()).thenReturn(START.plusSeconds(60));
        assertThat(service.dispatch(id, local)).isTrue();
        assertThatThrownBy(() -> tokens.resolveTaskId(original.forDelivery())).isInstanceOf(TaskLinkException.class);
    }

    private SmsSender.Attempt loseResponse(long taskId) {
        long id = service.enqueue(taskId, "dummy-a");
        service.dispatch(id, (attempt, task, phone, token) -> new SmsSender.Rejected(UNKNOWN));
        return new SmsSender.Attempt(id, 1);
    }

    @Test
    void confirmedAcceptanceNeverResendsAndLooksUpOnlyTheOriginalAttempt() {
        var attempt = loseResponse(1);
        var calls = new AtomicInteger();
        var scheduler = new SmsConfirmationScheduler(service, candidate -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(candidate.providerKey()).isEqualTo(attempt.providerKey());
            calls.incrementAndGet();
            return new SmsSender.Accepted("confirmed");
        }, 10);
        scheduler.confirmPending();
        scheduler.confirmPending();
        assertThat(calls.get()).isOne();
        var row = repository.findById(attempt.messageId()).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(SENT);
        assertThat(row.getProviderMessageId()).isEqualTo("confirmed");
        assertThat(row.getNextConfirmationAt()).isNull();
        assertThat(row.getRetryCount()).isZero();
        assertThat(service.dispatch(attempt.messageId(), local)).isFalse();
    }

    @Test
    void unavailableLookupDefersOnlyOneMessageAndDoesNotConsumeRetries() {
        var first = loseResponse(1);
        var second = loseResponse(2);
        new SmsConfirmationScheduler(service, candidate -> {
            if (candidate.equals(first)) {
                throw new IllegalStateException("provider detail");
            }
            return new SmsSender.Accepted("confirmed");
        }, 10).confirmPending();
        assertThat(repository.findById(second.messageId()).orElseThrow().getStatus()).isEqualTo(SENT);
        var pending = repository.findById(first.messageId()).orElseThrow();
        assertThat(pending.getStatus()).isEqualTo(QUEUED);
        assertThat(pending.getRetryCount()).isZero();
        assertThat(pending.getNextRetryAt()).isNull();
        when(clock.instant()).thenReturn(START.plusSeconds(300).minusNanos(1000));
        assertThat(service.confirmationCandidates(0, 10)).isEmpty();
        assertThat(service.confirm(first, ignored -> { throw new AssertionError(); })).isFalse();
        when(clock.instant()).thenReturn(START.plusSeconds(300));
        assertThat(service.confirmationCandidates(0, 10)).containsExactly(first);
        assertThat(service.confirm(first, ignored -> new SmsSender.Rejected(UNKNOWN))).isFalse();
        when(clock.instant()).thenReturn(START.plusSeconds(600));
        assertThat(service.confirm(first, ignored -> null)).isFalse();
        assertThat(service.dueIds(10)).isEmpty();
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    @Test
    void confirmedTemporaryRejectionUsesExistingRetryAndRechecksPermission() {
        var first = loseResponse(1);
        var second = loseResponse(2);
        new SmsConfirmationScheduler(service, ignored -> new SmsSender.Rejected(TEMPORARY), 10).confirmPending();
        assertThat(service.dueIds(10)).isEmpty();
        assertThat(service.confirmationCandidates(0, 10)).isEmpty();
        jdbc.update("UPDATE handover_tasks SET status='ACCEPTED' WHERE id=2");
        when(clock.instant()).thenReturn(START.plusSeconds(60));
        var sends = new AtomicInteger();
        new SmsDispatchScheduler(service, (attempt, task, phone, token) -> {
            assertThat(attempt).isEqualTo(new SmsSender.Attempt(first.messageId(), 2));
            sends.incrementAndGet();
            return new SmsSender.Accepted("retry");
        }, 10).dispatchDue();
        assertThat(sends.get()).isOne();
        assertThat(repository.findById(first.messageId()).orElseThrow().getStatus()).isEqualTo(SENT);
        assertThat(repository.findById(second.messageId()).orElseThrow().getStopReason())
                .isEqualTo(StopReason.ALREADY_DECIDED);
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    @Test
    void interruptedAttemptRequiresTimeoutAndFinalFailureIsPublishedOnce() {
        long id = service.enqueue(1, "dummy-a");
        new TransactionTemplate(manager).executeWithoutResult(tx ->
                repository.lockById(id).orElseThrow().claim(LocalDateTime.ofInstant(START, ZoneOffset.UTC)));
        var attempt = new SmsSender.Attempt(id, 1);
        assertThat(service.confirm(attempt, ignored -> { throw new AssertionError(); })).isFalse();
        when(clock.instant()).thenReturn(START.plusSeconds(600));
        assertThat(service.confirm(attempt, ignored -> new SmsSender.Rejected(PERMANENT))).isTrue();
        assertThat(service.confirm(attempt, ignored -> { throw new AssertionError(); })).isFalse();
        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo(FAILED);
        assertThat(events.stream(SmsDeliveryFailed.class)).containsExactly(new SmsDeliveryFailed(id, 1));
    }

    @Test
    void overlappingWorkersOnlyLookUpOnceAndLateResponseCannotOverwriteNewerResult() throws Exception {
        var attempt = loseResponse(1);
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var old = pool.submit(() -> service.confirm(attempt, ignored -> {
                started.countDown();
                try {
                    assertThat(finish.await(20, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                return new SmsSender.Rejected(PERMANENT);
            }));
            try {
                assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(service.confirm(attempt, ignored -> { throw new AssertionError(); })).isFalse();
                // 조회 중단을 가정해 재조회 시각까지 이동한다. 새 조회 역시 미확정이면 이전 응답은 무시한다.
                when(clock.instant()).thenReturn(START.plusSeconds(300));
                assertThat(service.confirm(attempt, ignored -> new SmsSender.Rejected(UNKNOWN))).isFalse();
            } finally {
                finish.countDown();
            }
            assertThat(old.get(10, TimeUnit.SECONDS)).isFalse();
        }
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
        when(clock.instant()).thenReturn(START.plusSeconds(600));
        assertThat(service.confirm(attempt, ignored -> new SmsSender.Accepted("newer"))).isTrue();
    }

    @Test
    void confirmedAcceptanceWinsOverLateLookupRejection() {
        var attempt = loseResponse(1);
        boolean applied = service.confirm(attempt, candidate -> {
            assertThat(service.reconcile(candidate, new SmsSender.Accepted("confirmed-first"))).isTrue();
            return new SmsSender.Rejected(PERMANENT);
        });
        assertThat(applied).isFalse();
        var row = repository.findById(attempt.messageId()).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(SENT);
        assertThat(row.getProviderMessageId()).isEqualTo("confirmed-first");
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    @Test
    void originalDispatchCanCompleteDuringConfirmation() {
        long id = service.enqueue(1, "dummy-a");
        service.dispatch(id, (attempt, task, phone, token) -> {
            when(clock.instant()).thenReturn(START.plusSeconds(600));
            assertThat(service.confirm(attempt, ignored -> new SmsSender.Rejected(UNKNOWN))).isFalse();
            return new SmsSender.Accepted("original");
        });
        var row = repository.findById(id).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(SENT);
        assertThat(row.getNextConfirmationAt()).isNull();
        assertThat(service.confirmationCandidates(0, 10)).isEmpty();
    }

    @Test
    void twoTasksForOneRecipientHaveIndependentResults() {
        long first = service.enqueue(1, "dummy-a");
        long second = service.enqueue(2, "dummy-a");
        assertThat(service.dueIds(20)).contains(first, second);
        service.dispatch(first, (id, task, phone, token) -> new SmsSender.Rejected(PERMANENT));
        service.dispatch(second, local);
        assertThat(repository.findById(first).orElseThrow().getStatus()).isEqualTo(FAILED);
        var sent = repository.findById(second).orElseThrow();
        assertThat(sent.getStatus()).isEqualTo(SENT);
        assertThat(sent.getProviderMessageId()).isEqualTo("local-" + second + "-1");
        assertThat(service.dueIds(20)).doesNotContain(first, second);
        if (WITH_NOTIFICATIONS) {
            // 같은 수신자의 성공 업무와 구분해 실패한 업무의 소유자에게만 한 건을 저장한다.
            assertThat(jdbc.queryForList("""
                    SELECT user_id, handover_id, task_template_id, notification_type, event_key
                    FROM notifications
                    """)).singleElement().satisfies(row -> {
                assertThat(row.get("user_id")).isEqualTo(11L);
                assertThat(row.get("handover_id")).isEqualTo(1L);
                assertThat(row.get("task_template_id")).isEqualTo(101L);
                assertThat(row.get("notification_type")).isEqualTo("DELIVERY_FAILED");
                assertThat(row.get("event_key")).isEqualTo("sms:" + first);
            });
        }
    }

    @Test
    void duplicateReservationIsRejectedByDatabase() {
        service.enqueue(3, "dummy-b");
        assertThatThrownBy(() -> service.enqueue(3, "dummy-b"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void retryOnlyRunsWhenDue() {
        long id = service.enqueue(4, "dummy-c");
        service.dispatch(id, (key, task, phone, token) -> new SmsSender.Rejected(TEMPORARY));
        var queued = repository.findById(id).orElseThrow();
        assertThat(queued.getStatus()).isEqualTo(QUEUED);
        assertThat(queued.getNextRetryAt()).isAfter(queued.getLastAttemptAt());
        assertThat(service.dispatch(id, local)).isFalse();
        when(clock.instant()).thenReturn(START.plusSeconds(60));
        assertThat(service.dispatch(id, local)).isTrue();
        var sent = repository.findById(id).orElseThrow();
        assertThat(sent.getRetryCount()).isEqualTo(1);
        assertThat(sent.getStatus()).isEqualTo(SENT);
    }

    @Test
    void missingProviderResponseSuspendsAutomaticRetry() {
        long id = service.enqueue(5, "dummy-d");
        service.dispatch(id, (key, task, phone, token) -> { throw new IllegalStateException(); });
        var held = repository.findById(id).orElseThrow();
        assertThat(held.getStatus()).isEqualTo(QUEUED);
        assertThat(held.getFailureCode()).isEqualTo(UNKNOWN);
        assertThat(held.getNextRetryAt()).isNull();
        assertThat(service.dueIds(20)).doesNotContain(id);
        assertThat(service.dispatch(id, local)).isFalse();
        var attempt = new SmsSender.Attempt(id, 1);
        var accepted = new SmsSender.Accepted("confirmed");
        assertThat(service.reconcile(attempt, accepted)).isTrue();
        assertThat(service.reconcile(attempt, accepted)).isFalse();
        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo(SENT);
    }

    @Test
    void confirmedRejectionReschedulesOnlyTheMatchingAttempt() {
        long id = service.enqueue(8, "dummy-test");
        service.dispatch(id, (attempt, task, phone, token) -> new SmsSender.Rejected(UNKNOWN));
        var rejected = new SmsSender.Rejected(TEMPORARY);
        assertThat(service.reconcile(new SmsSender.Attempt(id, 2), rejected)).isFalse();
        assertThat(service.reconcile(new SmsSender.Attempt(id, 1), rejected)).isTrue();
        assertThat(repository.findById(id).orElseThrow().getNextRetryAt()).isNotNull();
    }

    @Test
    void disablesMockSenderForMixedProfiles() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withInitializer(ctx -> ctx.getEnvironment().setActiveProfiles("local", "prod"))
                .withUserConfiguration(LocalSmsSender.class)
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(LocalSmsSender.class));
    }

    @Test
    void competingWorkersSendOnlyOnceOutsideTransaction() throws Exception {
        long id = service.enqueue(6, "dummy-e");
        var calls = new AtomicInteger();
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        SmsSender sender = (key, task, phone, token) -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            calls.incrementAndGet();
            return local.sendTaskRequest(key, task, phone, token);
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> dispatch = () -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return service.dispatch(id, sender);
            };
            var first = pool.submit(dispatch);
            var second = pool.submit(dispatch);
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isNotEqualTo(second.get(10, TimeUnit.SECONDS));
        }
        assertThat(calls.get()).isOne();
        assertThat(repository.findById(id).orElseThrow().getStatus()).isEqualTo(SENT);
    }

    @ParameterizedTest
    @EnumSource(StopReason.class)
    void stopsInvalidRequestsBeforeFirstAttempt(StopReason reason) {
        String phone = reason == StopReason.RECIPIENT_MISMATCH ? "dummy-other" : "dummy-a";
        long id = service.enqueue(1, phone);
        switch (reason) {
            case HANDOVER_ENDED -> jdbc.update("UPDATE handovers SET status = 'ENDED'");
            case DELEGATION_ENDED -> jdbc.update("UPDATE delegations SET status = 'REVOKED'");
            case SHARE_EXPIRED -> jdbc.update("UPDATE handover_tasks SET share_until = '2026-12-20 00:00:00'");
            case ACCESS_REVOKED -> jdbc.update("UPDATE handover_tasks SET access_revoked_at = UTC_TIMESTAMP(6)");
            case ALREADY_DECIDED -> jdbc.update("UPDATE handover_tasks SET status = 'ACCEPTED'");
            case RECIPIENT_MISMATCH -> { /* 대기열에 다른 수신 번호를 입력했다. */ }
        }
        assertThat(service.dispatch(id, (attempt, task, number, token) -> { throw new AssertionError(); })).isFalse();
        assertThat(activeTokens()).isZero();
        var stopped = repository.findById(id).orElseThrow();
        assertThat(stopped.getStatus()).isEqualTo(FAILED);
        assertThat(stopped.getStopReason()).isEqualTo(reason);
        assertThat(stopped.getFailureCode()).isNull();
        assertThat(stopped.getLastAttemptAt()).isNull();
        assertThat(service.dueIds(10)).isEmpty();
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    @Test
    void retryAtExactDeadlineIsStoppedWithoutCountingAnotherAttempt() {
        long id = service.enqueue(1, "dummy-a");
        service.dispatch(id, (attempt, task, phone, token) -> new SmsSender.Rejected(TEMPORARY));
        jdbc.update("UPDATE handover_tasks SET share_until = '2026-12-20 00:01:00'");
        when(clock.instant()).thenReturn(START.plusSeconds(60));
        new SmsDispatchScheduler(service, local, 10).dispatchDue();
        var message = repository.findById(id).orElseThrow();
        assertThat(message.getStopReason()).isEqualTo(StopReason.SHARE_EXPIRED);
        assertThat(message.getRetryCount()).isZero();
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    @Test
    void interruptedClaimRequiresConfirmationEvenAfterTimeout() {
        long id = service.enqueue(1, "dummy-a");
        var attempt = new SmsSender.Attempt(id, 1);
        new TransactionTemplate(manager).executeWithoutResult(tx ->
                repository.lockById(id).orElseThrow().claim(LocalDateTime.ofInstant(START, ZoneOffset.UTC)));
        when(clock.instant()).thenReturn(START.plusSeconds(600).minusNanos(1000));
        assertThat(service.confirmationCandidates(0, 10)).isEmpty();
        var rejection = new SmsSender.Rejected(PERMANENT);
        assertThat(service.reconcile(attempt, rejection)).isFalse();
        when(clock.instant()).thenReturn(START.plusSeconds(600));
        assertThat(service.confirmationCandidates(0, 10)).containsExactly(attempt);
        assertThat(service.confirmationCandidates(id, 10)).isEmpty();
        assertThat(service.dispatch(id, local)).isFalse();
        assertThat(service.reconcile(attempt, rejection)).isTrue();
        assertThat(service.reconcile(attempt, rejection)).isFalse();
        assertThat(events.stream(SmsDeliveryFailed.class)).containsExactly(new SmsDeliveryFailed(id, 1));
        assertThat(service.confirmationCandidates(0, 10)).isEmpty();
    }

    @Test
    void schedulerHandlesTemporaryFailuresAndPublishesOnlyFinalFailure() {
        long id = service.enqueue(1, "dummy-a");
        var calls = new AtomicInteger();
        var scheduler = new SmsDispatchScheduler(service, (attempt, task, phone, token) -> {
            assertThat(attempt.number()).isEqualTo(calls.incrementAndGet());
            return new SmsSender.Rejected(TEMPORARY);
        }, 10);
        for (long minute : new long[] {0, 1, 6, 21}) {
            assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
            when(clock.instant()).thenReturn(START.plusSeconds(minute * 60));
            scheduler.dispatchDue();
            scheduler.dispatchDue();
        }
        assertThat(calls.get()).isEqualTo(4);
        assertThat(events.stream(SmsDeliveryFailed.class)).containsExactly(new SmsDeliveryFailed(id, 1));
    }

    @Test
    void guardFailureDefersOnlyOneTaskWithoutConsumingAnAttempt() {
        long first = service.enqueue(1, "dummy-a");
        long second = service.enqueue(2, "dummy-a");
        doThrow(new IllegalStateException()).doCallRealMethod()
                .when(guard).check(new SmsSender.Attempt(first, 1));
        var scheduler = new SmsDispatchScheduler(service, local, 2);
        scheduler.dispatchDue();
        var waiting = repository.findById(first).orElseThrow();
        assertThat(waiting.getLastAttemptAt()).isNull();
        assertThat(waiting.getStatus()).isEqualTo(QUEUED);
        assertThat(repository.findById(second).orElseThrow().getStatus()).isEqualTo(SENT);
        when(clock.instant()).thenReturn(START.plusSeconds(59));
        assertThat(service.dueIds(2)).isEmpty();
        when(clock.instant()).thenReturn(START.plusSeconds(60));
        scheduler.dispatchDue();
        var sent = repository.findById(first).orElseThrow();
        assertThat(sent.getStatus()).isEqualTo(SENT);
        assertThat(sent.getRetryCount()).isZero();
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    @Test
    void schedulerIsolatesOneProviderTimeoutFromTheNextTask() {
        long first = service.enqueue(1, "dummy-a");
        long second = service.enqueue(2, "dummy-a");
        var scheduler = new SmsDispatchScheduler(service, (attempt, task, phone, token) -> {
            if (task == 1) {
                throw new IllegalStateException();
            }
            return local.sendTaskRequest(attempt, task, phone, token);
        }, 2);
        scheduler.dispatchDue();
        assertThat(service.confirmationCandidates(0, 10)).containsExactly(new SmsSender.Attempt(first, 1));
        assertThat(repository.findById(second).orElseThrow().getStatus()).isEqualTo(SENT);
        assertThat(events.stream(SmsDeliveryFailed.class)).isEmpty();
    }

    @Test
    void handoverRollbackAlsoRemovesReservation() {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            service.enqueue(7, "dummy-f");
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sms_messages WHERE handover_task_id = 7",
                Long.class)).isZero();
    }
}
