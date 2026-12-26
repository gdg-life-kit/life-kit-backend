package com.lifekit.backend.progress.service;

import static com.lifekit.backend.progress.dto.ProgressRequest.Type.*;
import static com.lifekit.backend.progress.dto.WorkResponse.Status.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.when;

import com.lifekit.backend.progress.dto.ProgressRequest;
import com.lifekit.backend.progress.dto.WorkResponse;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@Import(ProgressTestConfig.class)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {"/link/participants.sql", "/progress/references.sql"})
class TaskProgressIntegrationTest {

    private static final LocalDateTime END = LocalDateTime.of(2027, 1, 24, 15, 0);
    private static final ProgressRequest MEMO = new ProgressRequest(NOTE, "진행 예시");
    private static final ProgressRequest DONE = new ProgressRequest(COMPLETE, null);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///progress");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired TaskProgressService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired PlatformTransactionManager manager;
    @MockitoBean Clock clock;
    private final String key = UUID.randomUUID().toString();

    @BeforeEach
    void prepare() {
        at(END.minusHours(1));
        jdbc.update("DELETE FROM test_keys");
        jdbc.update("DELETE FROM task_progress_logs");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("UPDATE delegations SET status = 'ACTIVE'");
        jdbc.update("UPDATE handovers SET status = 'ACTIVE'");
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, title, handover_recipient_id, task_template_id, status, share_until)
                VALUES (3, 'rq_a', '업무 A', 1, 1, 'ACCEPTED', ?), (4, 'rq_b', '업무 B', 1, 2, 'ACCEPTED', ?)
                """, END, END);
        jdbc.update("""
                INSERT INTO task_access_tokens(id, handover_task_id, token_hash, created_at, expires_at)
                VALUES (7, 3, SHA2(UUID(),256), '2026-01-01', ?),
                       (8, 4, SHA2(UUID(),256), '2026-01-01', ?)
                """, END.plusDays(1), END);
    }

    private void at(LocalDateTime utc) {
        when(clock.instant()).thenReturn(utc.toInstant(ZoneOffset.UTC));
    }

    private WorkResponse write(String requestKey, ProgressRequest input) {
        return service.write(7, requestKey, input);
    }

    private int count() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM task_progress_logs", Integer.class);
    }

    @Test
    void replayReturnsCurrentWorkWithEveryRecordInStableOrder() {
        assertThat(write(key, MEMO).status()).isEqualTo(IN_PROGRESS);
        write(UUID.randomUUID().toString(), MEMO);
        String complete = UUID.randomUUID().toString();
        var work = write(complete, DONE);
        assertThat(work.status()).isEqualTo(COMPLETED);
        assertThat(work.records()).extracting(WorkResponse.Entry::type).containsExactly(NOTE, NOTE, COMPLETE);
        assertThat(work.expiresAt().toString()).isEqualTo("2027-01-25T00:00+09:00");
        assertThat(jdbc.queryForList("SELECT previous_status FROM task_progress_logs ORDER BY id", String.class))
                .containsExactly("ACCEPTED", "IN_PROGRESS", "IN_PROGRESS");
        assertThat(jdbc.queryForList("SELECT changed_status FROM task_progress_logs ORDER BY id", String.class))
                .containsExactly("IN_PROGRESS", "IN_PROGRESS", "COMPLETED");
        at(END.minusMinutes(1));
        assertThat(write(key, MEMO)).isEqualTo(work);
        assertThat(write(complete, DONE)).isEqualTo(work);
        assertThat(jdbc.queryForObject("SELECT completed_at FROM handover_tasks WHERE id = 3", LocalDateTime.class))
                .isEqualTo(END.minusHours(1));
        assertThatThrownBy(() -> write(key, DONE)).hasMessage("IDEMPOTENCY_KEY_REUSED");
        assertThatThrownBy(() -> write(UUID.randomUUID().toString(), MEMO)).hasMessage("WORK_COMPLETED");
        assertThat(count()).isEqualTo(3);
        var body = json.readTree(json.writeValueAsString(work));
        assertThat(body.size()).isEqualTo(6);
        assertThat(body.get("records").get(2).has("note")).isFalse();
        assertThat(body.get("records").get(0).size()).isEqualTo(3);
        assertThat(work.toString()).doesNotContain(MEMO.note(), "가상 값", "업무 A");
    }

    @Test
    void sameRecipientAndKeyDoNotShareRecordsOrFieldsBetweenTasks() {
        var a = write(key, new ProgressRequest(COMPLETE, "완료 예시"));
        var b = service.write(8, key, MEMO);
        assertThat(a.requestId()).isEqualTo("rq_a");
        assertThat(a.records().getFirst().note()).isEqualTo("완료 예시");
        assertThat(b.requestId()).isEqualTo("rq_b");
        assertThat(b.status()).isEqualTo(IN_PROGRESS);
        assertThat(b.records()).hasSize(1);
        assertThat(b.sharedInfo()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT status FROM handovers", String.class)).isEqualTo("ACTIVE");
        jdbc.update("UPDATE test_keys SET record_id = (SELECT id FROM task_progress_logs WHERE handover_task_id = 4)"
                + " WHERE token_id = 7");
        assertThatThrownBy(() -> write(key, new ProgressRequest(COMPLETE, "완료 예시")))
                .hasMessage("REQUEST_FORBIDDEN");
    }

    @Test
    void validatesInputBeforeClaim() {
        assertThatThrownBy(() -> service.write(0, key, MEMO)).hasMessage("INVALID_LINK");
        assertThatThrownBy(() -> write(null, MEMO)).hasMessage("INVALID_INPUT");
        assertThatThrownBy(() -> write("1-2-3-4-5", MEMO)).hasMessage("INVALID_INPUT");
        assertThatThrownBy(() -> write(key, null)).hasMessage("INVALID_INPUT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_keys", Integer.class)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "REJECTED"})
    void deniesWritesBeforeAcceptance(String status) {
        jdbc.update("UPDATE handover_tasks SET status = ?", status);
        assertThatThrownBy(() -> write(key, MEMO)).hasMessage("REQUEST_FORBIDDEN");
        assertThatThrownBy(() -> write(key, DONE)).hasMessage("REQUEST_FORBIDDEN");
        assertThat(count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE delegations SET status = 'REVOKED'",
            "UPDATE handovers SET status = 'ENDED'",
            "UPDATE task_access_tokens SET revoked_at = UTC_TIMESTAMP(6)",
            "UPDATE task_access_tokens SET expires_at = '2027-01-24 14:00:00'",
            "UPDATE handover_tasks SET access_revoked_at = UTC_TIMESTAMP(6)",
            "UPDATE handover_tasks SET status = 'EXPIRED'"
    })
    void deniesReplayAndNewWritesAfterClosure(String change) {
        write(key, MEMO);
        jdbc.update(change);
        assertThatThrownBy(() -> write(key, MEMO)).hasMessage("ACCESS_ENDED");
        assertThatThrownBy(() -> write(key, DONE)).hasMessage("ACCESS_ENDED");
        assertThatThrownBy(() -> write(UUID.randomUUID().toString(), DONE)).hasMessage("ACCESS_ENDED");
        assertThat(count()).isOne();
    }

    @Test
    void rejectsReplayAtDeadlineAndAfter() {
        at(END.minusNanos(1000));
        write(key, DONE);
        at(END);
        assertThatThrownBy(() -> write(key, DONE)).hasMessage("ACCESS_ENDED");
        at(END.plusNanos(1000));
        assertThatThrownBy(() -> write(key, DONE)).hasMessage("ACCESS_ENDED");
    }

    @Test
    void insertFailureRollsBackClaimStatusAndCompletionTime() {
        // 테스트 전용 제약으로 상태 변경 직후의 실제 INSERT만 실패시킨다.
        jdbc.execute("ALTER TABLE task_progress_logs ADD CONSTRAINT reject_insert CHECK (record_type <> 'COMPLETE')");
        try {
            assertThatThrownBy(() -> write(key, DONE)).isInstanceOf(DataAccessException.class);
        } finally {
            jdbc.execute("ALTER TABLE task_progress_logs DROP CHECK reject_insert");
        }
        assertThat(count()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_keys", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM handover_tasks WHERE id = 3 "
                + "AND status = 'ACCEPTED' AND version = 0 AND completed_at IS NULL", Integer.class)).isOne();
        assertThat(write(key, DONE).status()).isEqualTo(COMPLETED);
    }

    private List<String> race(ProgressRequest first, ProgressRequest second, String otherKey) throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(action(first, key, start));
            var b = pool.submit(action(second, otherKey, start));
            start.countDown();
            return List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
        }
    }

    private Callable<String> action(ProgressRequest input, String requestKey, CountDownLatch start) {
        return () -> {
            start.await();
            try {
                return write(requestKey, input).status().name();
            } catch (ProgressException failure) {
                return failure.getCode().name();
            }
        };
    }

    @Test
    void duplicateMemoRunsOnce() throws Exception {
        assertThat(race(MEMO, MEMO, key)).containsOnly("IN_PROGRESS");
        assertThat(count()).isOne();
    }

    @Test
    void independentConcurrentNotesAreBothSaved() throws Exception {
        assertThat(race(MEMO, MEMO, UUID.randomUUID().toString())).containsOnly("IN_PROGRESS");
        assertThat(write(key, MEMO).records()).hasSize(2);
    }

    @Test
    void onlyOneCompletionWins() throws Exception {
        assertThat(race(DONE, DONE, UUID.randomUUID().toString()))
                .containsExactlyInAnyOrder("COMPLETED", "WORK_COMPLETED");
        assertThat(count()).isOne();
    }

    @Test
    void memoCannotFollowConcurrentCompletion() throws Exception {
        var results = race(MEMO, DONE, UUID.randomUUID().toString());
        assertThat(results.get(1)).isEqualTo("COMPLETED");
        assertThat(results.getFirst()).isIn("IN_PROGRESS", "WORK_COMPLETED");
        var expected = results.getFirst().equals("IN_PROGRESS") ? List.of("NOTE", "COMPLETE") : List.of("COMPLETE");
        assertThat(jdbc.queryForList("SELECT record_type FROM task_progress_logs ORDER BY id", String.class))
                .isEqualTo(expected);
    }

    @Test
    void handoverClosureWinsBeforeCompletion() throws Exception {
        var started = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var job = new TransactionTemplate(manager).execute(tx -> {
                jdbc.update("UPDATE handovers SET status = 'ENDED'");
                var pending = pool.submit(() -> {
                    started.countDown();
                    assertThatThrownBy(() -> write(key, DONE)).hasMessage("ACCESS_ENDED");
                });
                try {
                    assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                return pending;
            });
            job.get(15, TimeUnit.SECONDS);
        }
        assertThat(count()).isZero();
    }
}
