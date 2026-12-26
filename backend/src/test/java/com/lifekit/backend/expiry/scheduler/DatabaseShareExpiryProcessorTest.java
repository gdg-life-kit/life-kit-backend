package com.lifekit.backend.expiry.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.lifekit.backend.expiry.repository.ShareExpiryRepository;
import com.lifekit.backend.expiry.service.ExpiryReminderWriter;
import com.lifekit.backend.expiry.service.ShareExpiryPolicy;
import com.lifekit.backend.expiry.service.ShareExpiryService;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@DirtiesContext
@SpringBootTest
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/expiry/references.sql")
// 알림 모듈 없이도 저장 실패 시 같은 트랜잭션에서 롤백되는지 확인하는 테스트 전용 테이블이다.
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = """
        CREATE TABLE test_reminders (
            event_key VARCHAR(128) PRIMARY KEY, owner_id BIGINT, task_id BIGINT, message VARCHAR(200)
        );
        """)
class DatabaseShareExpiryProcessorTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2027, 1, 24, 0, 0);
    private static final LocalDateTime TODAY_END = NOW.plusHours(15);
    private static final ShareExpiryPolicy POLICY = new ShareExpiryPolicy(NOW, TODAY_END.plusDays(7));

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///expiry");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired ShareExpiryRepository repository;
    @Autowired PlatformTransactionManager manager;
    private final ShareExpiryService service = mock(ShareExpiryService.class);
    private final ExpiryReminderWriter writer = (key, owner, task, message) -> jdbc.update("""
            INSERT INTO test_reminders VALUES (?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE event_key = event_key
            """, key, owner, task, message);
    private ShareExpiryScheduler scheduler;

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM sms_messages");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("DELETE FROM task_share_settings");
        jdbc.update("DELETE FROM task_templates");
        jdbc.update("DELETE FROM notification_settings");
        jdbc.update("DELETE FROM test_reminders");
        jdbc.update("UPDATE handovers SET status = 'ACTIVE'");
        when(service.currentPolicy()).thenReturn(POLICY);
        scheduler = scheduler(writer);
    }

    private ShareExpiryScheduler scheduler(ExpiryReminderWriter sink) {
        // 두 건씩 조회해 한 실행 안에서 여러 페이지를 처리한다.
        return new ShareExpiryScheduler(service, new DatabaseShareExpiryProcessor(
                repository, service, Optional.of(sink), manager, 2));
    }

    private void task(long id, String status, LocalDateTime deadline) {
        // 같은 테스트에서 예고 대상 원본과 인계 업무를 독립적으로 구성할 수 있도록 ID를 분리한다.
        long templateId = 1000 + id;
        template(templateId, 1);
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
                VALUES (?, ?, 1, ?, '업무', ?, ?)
                """, id, "ht_" + id, templateId, status, deadline);
    }

    private void delivery(long taskId) {
        jdbc.update("""
                INSERT INTO task_access_tokens (handover_task_id, token_hash, expires_at, created_at)
                VALUES (?, SHA2(UUID(), 256), ?, ?)
                """, taskId, TODAY_END, NOW.minusDays(1));
        jdbc.update("""
                INSERT INTO sms_messages (handover_task_id, message_type, recipient_phone_number, next_retry_at)
                VALUES (?, 'TASK_REQUEST', 'dummy', ?)
                """, taskId, TODAY_END);
    }

    private void template(long id, long owner) {
        jdbc.update("""
                INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title)
                VALUES (?, ?, ?, ?, 'HOME', '업무')
                """, id, "tk_" + id, owner, owner);
    }

    private void setting(long id, LocalDateTime deadline) {
        setting(id, 1, deadline);
    }

    private void setting(long id, long owner, LocalDateTime deadline) {
        template(id, owner);
        jdbc.update("INSERT INTO task_share_settings (id, task_template_id, share_until) VALUES (?, ?, ?)",
                id + 10, id, deadline);
    }

    private List<Long> notified() {
        return jdbc.queryForList("SELECT task_template_id FROM task_share_settings "
                + "WHERE expiry_notified_at IS NOT NULL ORDER BY task_template_id", Long.class);
    }

    @Test
    void stopsOnlyExpiredDeliveriesAndPreservesOriginalRevocations() {
        for (long id = 1; id <= 4; id++) {
            task(id, id == 3 ? "COMPLETED" : "PENDING", id == 4 ? NOW.plusNanos(1000) : NOW);
            delivery(id);
        }
        jdbc.update("""
                UPDATE sms_messages SET failure_code='TEMPORARY', retry_count=2, last_attempt_at=?
                WHERE handover_task_id=2
                """, NOW.minusMinutes(1));
        jdbc.update("UPDATE task_access_tokens SET revoked_at=? WHERE handover_task_id=1", NOW.minusHours(1));
        jdbc.update("UPDATE sms_messages SET status='SENT', next_retry_at=NULL WHERE handover_task_id=3");
        scheduler.expireTasks();
        scheduler.expireTasks();
        assertThat(jdbc.queryForList("SELECT revoked_at FROM task_access_tokens ORDER BY handover_task_id",
                LocalDateTime.class)).containsExactly(NOW.minusHours(1), NOW, NOW, null);
        assertThat(jdbc.queryForList("SELECT status FROM sms_messages ORDER BY handover_task_id", String.class))
                .containsExactly("FAILED", "FAILED", "SENT", "QUEUED");
        assertThat(jdbc.queryForList("""
                SELECT retry_count FROM sms_messages
                WHERE stop_reason='SHARE_EXPIRED' AND failure_code IS NULL AND next_retry_at IS NULL AND version=1
                ORDER BY handover_task_id
                """, Integer.class)).containsExactly(0, 2);
        assertThat(repository.expiredTaskIds(POLICY, 0, 10)).isEmpty();
    }

    @Test
    void rollsBackTaskAndTokenIfStoppingFailsAndContinuesWithNextTask() {
        for (long id = 1; id <= 2; id++) {
            task(id, "PENDING", NOW);
            delivery(id);
        }
        jdbc.execute("ALTER TABLE sms_messages ADD CONSTRAINT reject_stop CHECK (handover_task_id <> 1 OR stop_reason IS NULL)");
        try {
            scheduler.expireTasks();
        } finally {
            jdbc.execute("ALTER TABLE sms_messages DROP CHECK reject_stop");
        }
        assertThat(jdbc.queryForList("SELECT version FROM handover_tasks ORDER BY id", Long.class)).containsExactly(0L, 1L);
        assertThat(jdbc.queryForList("SELECT handover_task_id FROM task_access_tokens WHERE revoked_at IS NULL",
                Long.class)).containsExactly(1L);
        assertThat(repository.expiredTaskIds(POLICY, 0, 10)).containsExactly(1L);
        scheduler.expireTasks();
        assertThat(repository.expiredTaskIds(POLICY, 0, 10)).isEmpty();
        assertThat(jdbc.queryForList("SELECT stop_reason FROM sms_messages", String.class)).containsOnly("SHARE_EXPIRED");
    }

    @Test
    void repairsPreviouslyExpiredTaskWithoutChangingItsHistory() {
        task(1, "REJECTED", NOW);
        delivery(1);
        jdbc.update("UPDATE handover_tasks SET access_revoked_at=?, version=5", NOW.minusHours(1));
        scheduler.expireTasks();
        assertThat(jdbc.queryForObject("SELECT version FROM handover_tasks", Long.class)).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT access_revoked_at FROM handover_tasks", LocalDateTime.class))
                .isEqualTo(NOW.minusHours(1));
        assertThat(jdbc.queryForObject("SELECT revoked_at FROM task_access_tokens", LocalDateTime.class)).isEqualTo(NOW);
        assertThat(jdbc.queryForObject("SELECT stop_reason FROM sms_messages", String.class)).isEqualTo("SHARE_EXPIRED");
    }

    @Test
    void catchesUpAfterRestartWithoutEndingHandoverOrOverwritingFinalResponses() {
        task(1, "PENDING", NOW);
        task(2, "ACCEPTED", NOW.minusDays(3));
        task(3, "IN_PROGRESS", NOW.minusDays(1));
        task(4, "COMPLETED", NOW);
        task(5, "REJECTED", NOW);
        task(6, "REVOKED", NOW);
        task(7, "EXPIRED", NOW);
        task(8, "PENDING", NOW.plusNanos(1000));
        jdbc.update("UPDATE handover_tasks SET access_revoked_at = ? WHERE id IN (6, 7)", NOW.minusHours(1));
        scheduler.expireTasks();
        scheduler(writer).expireTasks();
        assertThat(jdbc.queryForList("SELECT status FROM handover_tasks ORDER BY id", String.class))
                .containsExactly("EXPIRED", "EXPIRED", "EXPIRED", "COMPLETED", "REJECTED", "REVOKED", "EXPIRED", "PENDING");
        assertThat(jdbc.queryForList("SELECT version FROM handover_tasks ORDER BY id", Long.class))
                .containsExactly(1L, 1L, 1L, 1L, 1L, 0L, 0L, 0L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM handover_tasks WHERE access_revoked_at = ?",
                Long.class, NOW)).isEqualTo(5);
        jdbc.update("UPDATE handover_tasks SET share_until = ? WHERE id = 8", NOW);
        scheduler.expireTasks();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM handover_tasks WHERE access_revoked_at IS NULL",
                Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM handovers", String.class)).isEqualTo("ACTIVE");
    }

    @Test
    void rechecksDeadlineAndHandoverAfterCandidateSelection() {
        task(1, "PENDING", NOW);
        task(2, "ACCEPTED", NOW);
        delivery(1);
        var candidates = repository.expiredTaskIds(POLICY, 0, 2);
        assertThat(candidates).containsExactly(1L, 2L);
        jdbc.update("UPDATE handover_tasks SET share_until = ? WHERE id = 1", TODAY_END);
        repository.expireIfDue(1, NOW);
        assertThat(jdbc.queryForObject("SELECT revoked_at FROM task_access_tokens", LocalDateTime.class)).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM sms_messages", String.class)).isEqualTo("QUEUED");
        jdbc.update("UPDATE handovers SET status = 'ENDED'");
        assertThat(repository.lockActiveHandover(2)).isFalse();
        scheduler.expireTasks();
        assertThat(jdbc.queryForList("SELECT version FROM handover_tasks", Long.class)).containsOnly(0L);
    }

    @Test
    void handoverEndingBetweenSelectionAndLockWins() throws Exception {
        task(1, "ACCEPTED", NOW);
        var selected = new CountDownLatch(1);
        var observed = new ShareExpiryRepository(jdbc) {
            @Override
            public boolean lockActiveHandover(long id) {
                selected.countDown();
                return super.lockActiveHandover(id);
            }
        };
        var processor = new DatabaseShareExpiryProcessor(observed, service, Optional.empty(), manager, 2);
        try (var worker = Executors.newSingleThreadExecutor()) {
            var end = new TransactionTemplate(manager);
            var job = end.execute(tx -> {
                jdbc.update("UPDATE handovers SET status = 'ENDED' WHERE id = 1");
                // 종료가 커밋되기 전에는 다른 연결의 일반 조회에 아직 활성 인계로 보인다.
                var pending = worker.submit(() -> processor.expireTasks(POLICY));
                try {
                    assertThat(selected.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                return pending;
            });
            job.get(10, TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForObject("SELECT version FROM handover_tasks", Long.class)).isZero();
    }

    @Test
    void filtersRemindersAndUsesTaskAndDeadlineForDeduplication() {
        setting(1, TODAY_END);
        setting(2, POLICY.reminderLimitUtc());
        setting(3, POLICY.reminderLimitUtc().plusNanos(1000));
        setting(4, null);
        setting(5, NOW);
        setting(6, TODAY_END);
        setting(7, 2, TODAY_END);
        jdbc.update("UPDATE task_templates SET deleted_at = ? WHERE id = 6", NOW);
        jdbc.update("INSERT INTO notification_settings (user_id, expiry_enabled) VALUES (2, FALSE), (1, TRUE)");
        // #27이 클래스 경로에 있어도 저장 구현이 없는 환경을 명시적으로 검증한다.
        new DatabaseShareExpiryProcessor(repository, service, Optional.empty(), manager, 2).notifyOwners(POLICY);
        assertThat(notified()).isEmpty();
        scheduler.notifyOwners();
        assertThat(notified()).containsExactly(1L, 2L);
        assertThat(jdbc.queryForObject(
                "SELECT message FROM test_reminders WHERE owner_id = 1 AND task_id = 1", String.class))
                .contains("오늘");
        // 같은 종료일을 다시 저장한 경우와 실제로 종료일이 바뀐 경우를 구분한다.
        jdbc.update("UPDATE task_share_settings SET expiry_notified_at = NULL WHERE id = 11");
        scheduler(writer).notifyOwners();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_reminders", Long.class)).isEqualTo(2);
        jdbc.update("UPDATE task_share_settings SET expiry_notified_at = NULL, share_until = ? WHERE id = 11",
                TODAY_END.plusDays(1));
        scheduler.notifyOwners();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_reminders WHERE task_id = 1", Long.class))
                .isEqualTo(2);
    }

    @Test
    void rechecksTimeWhenReminderWaitsForLock() {
        setting(1, TODAY_END);
        when(service.currentPolicy()).thenReturn(POLICY, new ShareExpiryPolicy(TODAY_END, TODAY_END.plusDays(7)));
        scheduler.notifyOwners();
        assertThat(notified()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_reminders", Long.class)).isZero();
    }

    @Test
    void failedWriteRollsBackAndDoesNotBlockOtherPages() {
        for (int i = 1; i <= 3; i++) {
            setting(i, TODAY_END);
        }
        scheduler((key, owner, task, message) -> {
            writer.saveOnce(key, owner, task, message);
            if (task == 1) {
                throw new IllegalStateException();
            }
        }).notifyOwners();
        assertThat(notified()).containsExactly(2L, 3L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_reminders", Long.class)).isEqualTo(2);
        scheduler.notifyOwners();
        assertThat(notified()).containsExactly(1L, 2L, 3L);
    }

    @Test
    void concurrentRunsRevokeAndNotifyOnce() throws Exception {
        task(1, "PENDING", NOW);
        delivery(1);
        setting(1, TODAY_END);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Void> run = () -> {
                start.await();
                scheduler.expireTasks();
                scheduler.notifyOwners();
                return null;
            };
            var first = pool.submit(run);
            var second = pool.submit(run);
            start.countDown();
            first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForObject("SELECT version FROM handover_tasks", Long.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT version FROM sms_messages", Long.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_reminders", Long.class)).isOne();
        assertThat(notified()).containsExactly(1L);
    }
}
