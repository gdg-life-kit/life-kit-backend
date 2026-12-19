package com.lifekit.backend.sms.service;

import static com.lifekit.backend.sms.entity.SmsDeliveryStatus.*;
import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;
import static org.assertj.core.api.Assertions.*;

import com.lifekit.backend.sms.repository.SmsMessageRepository;
import com.lifekit.backend.sms.sender.LocalSmsSender;
import com.lifekit.backend.sms.sender.SmsSender;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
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
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        "CREATE TABLE handover_tasks (id BIGINT PRIMARY KEY)",
        "INSERT INTO handover_tasks VALUES (1),(2),(3),(4),(5),(6),(7),(8)"
})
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
        jdbc.update("UPDATE sms_messages SET next_retry_at = UTC_TIMESTAMP(6) - INTERVAL 1 DAY WHERE id = ?", id);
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
