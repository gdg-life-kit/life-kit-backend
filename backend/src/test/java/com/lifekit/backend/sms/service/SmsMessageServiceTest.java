package com.lifekit.backend.sms.service;

import static com.lifekit.backend.sms.entity.SmsDeliveryStatus.*;
import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import com.lifekit.backend.sms.entity.SmsMessage.StopReason;
import com.lifekit.backend.sms.repository.SmsMessageRepository;
import com.lifekit.backend.sms.scheduler.SmsConfirmationScheduler;
import com.lifekit.backend.sms.scheduler.SmsDispatchScheduler;
import com.lifekit.backend.sms.sender.LocalSmsSender;
import com.lifekit.backend.sms.sender.SmsSender;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@ActiveProfiles("test")
@RecordApplicationEvents
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/sms/references.sql")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "file:db/pending/create_sms_messages.sql")
class SmsMessageServiceTest {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///sms");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired SmsMessageService service;
    @Autowired SmsMessageRepository repository;
    @Autowired LocalSmsSender local;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @Autowired ApplicationEvents events;
    @MockitoBean Clock clock;
    @MockitoSpyBean JdbcSmsDispatchGuard guard;

    private static final Instant START = Instant.parse("2026-12-20T00:00:00Z");

    @BeforeEach
    void resetFixtures() {
        when(clock.instant()).thenReturn(START);
        jdbc.update("DELETE FROM sms_messages");
        jdbc.update("UPDATE handovers SET status = 'ACTIVE'");
        jdbc.update("UPDATE delegations SET status = 'ACTIVE'");
        jdbc.update("""
                UPDATE handover_tasks SET status = 'PENDING', access_revoked_at = NULL,
                share_until = '2026-12-21 00:00:00'
                """);
    }

    private SmsSender.Attempt loseResponse(long taskId) {
        long id = service.enqueue(taskId, "dummy-a");
        service.dispatch(id, (attempt, task, phone) -> new SmsSender.Rejected(UNKNOWN));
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
        new SmsDispatchScheduler(service, (attempt, task, phone) -> {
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
        service.dispatch(id, (attempt, task, phone) -> {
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
        service.dispatch(first, (id, task, phone) -> new SmsSender.Rejected(PERMANENT));
        service.dispatch(second, local);
        assertThat(repository.findById(first).orElseThrow().getStatus()).isEqualTo(FAILED);
        var sent = repository.findById(second).orElseThrow();
        assertThat(sent.getStatus()).isEqualTo(SENT);
        assertThat(sent.getProviderMessageId()).isEqualTo("local-" + second + "-1");
        assertThat(service.dueIds(20)).doesNotContain(first, second);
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
        service.dispatch(id, (key, task, phone) -> new SmsSender.Rejected(TEMPORARY));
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
        service.dispatch(id, (key, task, phone) -> { throw new IllegalStateException(); });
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
        service.dispatch(id, (attempt, task, phone) -> new SmsSender.Rejected(UNKNOWN));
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
        SmsSender sender = (key, task, phone) -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            calls.incrementAndGet();
            return local.sendTaskRequest(key, task, phone);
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
        assertThat(service.dispatch(id, (attempt, task, number) -> { throw new AssertionError(); })).isFalse();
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
        service.dispatch(id, (attempt, task, phone) -> new SmsSender.Rejected(TEMPORARY));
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
        var scheduler = new SmsDispatchScheduler(service, (attempt, task, phone) -> {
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
                .when(guard).stopReason(new SmsSender.Attempt(first, 1));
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
        var scheduler = new SmsDispatchScheduler(service, (attempt, task, phone) -> {
            if (task == 1) {
                throw new IllegalStateException();
            }
            return local.sendTaskRequest(attempt, task, phone);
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
