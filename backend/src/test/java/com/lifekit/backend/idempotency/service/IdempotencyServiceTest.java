package com.lifekit.backend.idempotency.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.when;

import com.lifekit.backend.handover.end.dto.HandoverEndResponse;
import com.lifekit.backend.handover.end.service.EndIdempotency;
import com.lifekit.backend.handover.end.service.HandoverEndException;
import com.lifekit.backend.handover.start.dto.StartInput;
import com.lifekit.backend.handover.start.dto.Started;
import com.lifekit.backend.handover.start.service.StartException;
import com.lifekit.backend.handover.start.service.StartIdempotency;
import com.lifekit.backend.progress.dto.ProgressRequest;
import com.lifekit.backend.progress.service.ProgressException;
import com.lifekit.backend.progress.service.ProgressIdempotency;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "lifekit.idempotency.batch-size=1")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/idempotency/references.sql")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/db/migration/V14__create_idempotency_keys.sql")
class IdempotencyServiceTest {

    // 동시 요청마다 별도 트랜잭션을 사용하므로 테스트 클래스에 @Transactional을 적용하지 않는다.
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.flyway.locations", () -> "classpath:db/migration");
        // 이 격리 테스트는 V3 이후의 참조 테이블을 전용 SQL로 구성한다.
        properties.add("spring.flyway.target", () -> "3");
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///idempotency");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired IdempotencyService service;
    @Autowired StartIdempotency starts;
    @Autowired EndIdempotency ends;
    @Autowired ProgressIdempotency records;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired IdempotencyCleanupService cleanup;
    @Autowired PlatformTransactionManager manager;
    @MockitoBean Clock clock;
    private final String key = UUID.randomUUID().toString();
    private final UUID requestKey = UUID.fromString(key);
    private final Runnable allowed = () -> {};

    @BeforeEach
    void resetState() {
        when(clock.instant()).thenReturn(Instant.parse("2027-01-01T00:00:00Z"));
        jdbc.update("DELETE FROM idempotency_keys");
        jdbc.update("DELETE FROM test_reservations");
        jdbc.update("UPDATE delegations SET status = 'ACTIVE'");
        jdbc.update("UPDATE handovers SET status = IF(id = 1, 'ENDED', 'ACTIVE'), ended_by = IF(id = 1, 1, NULL)");
        jdbc.update("UPDATE handover_tasks SET status = 'ACCEPTED', share_until = '2099-01-01', access_revoked_at = NULL");
        jdbc.update("UPDATE task_access_tokens SET expires_at = '2099-01-01', revoked_at = NULL");
    }

    @Test
    void requiresBusinessTransactionBeforeClaimingKey() {
        assertThatThrownBy(() -> records.execute(1, requestKey,
                new ProgressRequest(ProgressRequest.Type.COMPLETE, null), allowed, () -> 4))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_keys", Long.class)).isZero();
    }

    @Test
    void startPreservesTaskOrderAndReplaysWithoutReservingAgain() {
        var input = new StartInput(1, List.of("tk_a", "tk_b"));
        var response = new Started("ho_b", Started.Status.ACTIVE, List.of(
                Started.Request.initial("rq_a", "예시", "담당자", LocalDateTime.of(2027, 1, 2, 0, 0))));
        var tx = new TransactionTemplate(manager);
        var calls = new AtomicInteger();
        java.util.function.Function<StartInput, Started> start = body -> tx.execute(status ->
                starts.execute(1, "dl_a", requestKey, body, () -> {
                    calls.incrementAndGet();
                    jdbc.update("INSERT INTO test_reservations VALUES (2)");
                    return new StartIdempotency.Result(2, response);
                }, id -> {
                    assertThat(id).isEqualTo(2);
                    return response;
                }));
        assertThat(start.apply(input)).isEqualTo(response);
        assertThat(start.apply(input)).isEqualTo(response);
        var changed = new StartInput(1, List.of("tk_b", "tk_a"));
        assertThatThrownBy(() -> start.apply(changed))
                .isInstanceOf(StartException.class).hasMessage("IDEMPOTENCY_KEY_REUSED");
        jdbc.update("UPDATE delegations SET status='REVOKED'");
        assertThatThrownBy(() -> start.apply(changed))
                .isInstanceOf(StartException.class).hasMessage("TASK_NOT_ALLOWED");
        assertThat(calls.get()).isOne();
    }

    @Test
    void endReplayUsesConfirmationOnlyAndRechecksActor() {
        var first = new HandoverEndResponse("ho_a", HandoverEndResponse.Status.ENDED,
                OffsetDateTime.parse("2027-01-01T00:00:00Z"), List.of("tk_a"));
        var tx = new TransactionTemplate(manager);
        var result = tx.execute(status -> ends.execute(1, "ho_a", requestKey,
                () -> new EndIdempotency.Result(1, first), id -> fail("최초 실행")));
        assertThat(result).isEqualTo(first);
        jdbc.update("UPDATE delegations SET status='REVOKED'");
        java.util.function.Supplier<HandoverEndResponse> retry = () -> tx.execute(status ->
                ends.execute(1, "ho_a", requestKey, () -> fail("종료 중복 실행"), id -> {
                    assertThat(id).isOne();
                    return new HandoverEndResponse("ho_a", first.status(), first.endedAt(), List.of());
                }));
        assertThat(retry.get().clearedTaskIds()).isEmpty();
        jdbc.update("UPDATE handovers SET ended_by=10 WHERE id=1");
        assertThatThrownBy(retry::get).isInstanceOf(HandoverEndException.class).hasMessage("FORBIDDEN");
    }

    @Test
    void completionReplayChecksAccessBeforeConflictAndSkipsInsert() {
        var completion = new ProgressRequest(ProgressRequest.Type.COMPLETE, null);
        var changed = new ProgressRequest(ProgressRequest.Type.NOTE, "예시");
        var tx = new TransactionTemplate(manager);
        var checks = new AtomicInteger();
        var writes = new AtomicInteger();
        java.util.function.Function<ProgressRequest, Long> write = input -> tx.execute(status ->
                records.execute(1, requestKey, input, checks::incrementAndGet, () -> {
                    writes.incrementAndGet();
                    jdbc.update("UPDATE handover_tasks SET status='COMPLETED' WHERE id=1");
                    return 4;
                }));
        assertThat(write.apply(completion)).isEqualTo(4);
        assertThat(write.apply(completion)).isEqualTo(4);
        assertThatThrownBy(() -> write.apply(changed))
                .isInstanceOf(ProgressException.class).hasMessage("IDEMPOTENCY_KEY_REUSED");
        assertThatThrownBy(() -> tx.execute(status -> records.execute(1, UUID.randomUUID(), completion,
                allowed, () -> fail("완료 후 신규 기록"))))
                .isInstanceOf(ProgressException.class).hasMessage("WORK_COMPLETED");
        jdbc.update("UPDATE task_access_tokens SET revoked_at=UTC_TIMESTAMP() WHERE id=1");
        assertThatThrownBy(() -> write.apply(changed))
                .isInstanceOf(ProgressException.class).hasMessage("ACCESS_ENDED");
        assertThat(checks.get()).isEqualTo(4);
        assertThat(writes.get()).isOne();
    }

    @Test
    void failedResponseRollsBackClaimAndAllowsRetryWithOriginalNote() {
        var note = new ProgressRequest(ProgressRequest.Type.NOTE, "메모 ");
        var tx = new TransactionTemplate(manager);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            records.execute(1, requestKey, note, allowed, () -> {
                jdbc.update("INSERT INTO test_reservations VALUES (4)");
                return 4;
            });
            throw new IllegalStateException("응답 구성 실패");
        })).hasMessage("응답 구성 실패");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_reservations", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_keys", Long.class)).isZero();
        tx.executeWithoutResult(status -> records.execute(1, requestKey, note, allowed, () -> 4));
        var trimmed = new ProgressRequest(ProgressRequest.Type.NOTE, "메모");
        assertThatThrownBy(() -> tx.execute(status -> records.execute(1, requestKey, trimmed, allowed, () -> 4)))
                .isInstanceOf(ProgressException.class).hasMessage("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void replayBypassesOnlyTheNewOperationGuard() {
        Runnable closed = () -> { throw new IllegalStateException("이미 완료"); };
        var end = IdempotencyRequest.end(1, "ho_a", key);
        service.execute(end, allowed, allowed, () -> 1);
        service.execute(progress(1), allowed, allowed, () -> 4);
        assertThat(service.execute(end, allowed, closed, () -> 2))
                .isEqualTo(new IdempotencyService.Result(1, true));
        assertThat(service.execute(progress(1), allowed, closed, () -> 5))
                .isEqualTo(new IdempotencyService.Result(4, true));
        var other = IdempotencyRequest.progress(1, UUID.randomUUID().toString(),
                json.createObjectNode().put("type", "COMPLETE"));
        assertThatThrownBy(() -> service.execute(other, allowed, closed, () -> 5))
                .isInstanceOf(IllegalStateException.class);
    }

    private IdempotencyRequest start(int version) {
        var body = json.createObjectNode().put("settingsVersion", version);
        body.putArray("taskIds").add("t1");
        return IdempotencyRequest.start(1, "dl_a", key, body);
    }

    private IdempotencyRequest progress(long tokenId) {
        return IdempotencyRequest.progress(tokenId, key, json.createObjectNode().put("type", "COMPLETE"));
    }

    @Test
    void sameKeyWithChangedInputDoesNotOverwriteOriginal() {
        assertThat(service.execute(start(1), allowed, () -> 2).replayed()).isFalse();
        assertThatThrownBy(() -> service.execute(start(2), allowed, () -> 1))
                .isInstanceOf(IdempotencyException.class).hasMessage("IDEMPOTENCY_KEY_REUSED");
        assertThat(service.execute(start(1), allowed, () -> 1))
                .isEqualTo(new IdempotencyService.Result(2, true));
    }

    @Test
    void separatesMembersResourcesAndTokenIds() {
        var end = IdempotencyRequest.end(1, "ho_a", key);
        assertThat(service.execute(end, allowed, () -> 1).replayed()).isFalse();
        assertThat(service.execute(IdempotencyRequest.end(2, "ho_a", key), allowed, () -> 1).replayed()).isFalse();
        assertThat(service.execute(IdempotencyRequest.end(1, "ho_b", key), allowed, () -> 2).replayed()).isFalse();
        assertThat(service.execute(progress(1), allowed, () -> 4).replayed()).isFalse();
        assertThat(service.execute(progress(2), allowed, () -> 5).replayed()).isFalse();
        assertThat(service.execute(end, allowed, () -> { throw new AssertionError(); }).replayed()).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM idempotency_keys WHERE idempotency_key = ?
                AND result_progress_log_id IS NOT NULL AND result_handover_id IS NULL
                """, Integer.class, key)).isEqualTo(2);
    }

    @Test
    void deniesReplayAfterAccessEnds() {
        service.execute(progress(1), allowed, () -> 4);
        Runnable expired = () -> { throw new IllegalStateException("ACCESS_ENDED"); };
        assertThatThrownBy(() -> service.execute(progress(1), expired, () -> 5))
                .isInstanceOf(IllegalStateException.class).hasMessage("ACCESS_ENDED");
    }

    @Test
    void rollbackRemovesBothClaimAndBusinessWrite() {
        assertThatThrownBy(() -> service.execute(start(1), allowed, () -> {
            jdbc.update("INSERT INTO test_reservations VALUES (1)");
            throw new IllegalStateException("failed");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_keys WHERE idempotency_key = ?",
                Integer.class, key)).isZero();
        var retry = service.execute(start(1), allowed, () -> {
            jdbc.update("INSERT INTO test_reservations VALUES (1)");
            return 1;
        });
        assertThat(retry.replayed()).isFalse();
    }

    @Test
    void startReplayRequiresTheOriginalActiveDelegationAndHandover() {
        service.execute(start(1), allowed, () -> 2);
        jdbc.update("UPDATE delegations SET status = 'REVOKED'");
        assertDenied(start(1), "TASK_NOT_ALLOWED");
        jdbc.update("UPDATE delegations SET status = 'ACTIVE'");
        jdbc.update("UPDATE handovers SET status = 'ENDED' WHERE id = 2");
        assertDenied(start(1), "TASK_NOT_ALLOWED");
    }

    @Test
    void onlyOriginalEndActorCanReplayConfirmationAfterRevocation() {
        var end = IdempotencyRequest.end(1, "ho_a", key);
        service.execute(end, allowed, () -> 1);
        jdbc.update("UPDATE delegations SET status = 'REVOKED'");
        assertThat(service.execute(end, allowed, () -> { throw new AssertionError(); }).replayed()).isTrue();
        jdbc.update("UPDATE handovers SET ended_by = 10 WHERE id = 1");
        assertDenied(end, "FORBIDDEN");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE task_access_tokens SET revoked_at = UTC_TIMESTAMP(6)",
            "UPDATE task_access_tokens SET expires_at = '2027-01-01 00:00:00'",
            "UPDATE handover_tasks SET share_until = '2027-01-01 00:00:00'",
            "UPDATE handover_tasks SET access_revoked_at = UTC_TIMESTAMP(6)",
            "UPDATE handovers SET status = 'ENDED'",
            "UPDATE delegations SET status = 'REVOKED'"
    })
    void accessEndsBeforeReplayOrBodyComparison(String change) {
        service.execute(progress(1), allowed, () -> 4);
        jdbc.update(change);
        assertDenied(progress(1), "ACCESS_ENDED");
        var changed = IdempotencyRequest.progress(1, key,
                json.createObjectNode().put("type", "NOTE").put("note", "다른 메모"));
        assertDenied(changed, "ACCESS_ENDED");
    }

    private void assertDenied(IdempotencyRequest request, String code) {
        assertThatThrownBy(() -> service.execute(request, allowed, () -> { throw new AssertionError(); }))
                .isInstanceOf(IdempotencyException.class).hasMessage(code);
    }

    @Test
    void completedTaskAllowsReplayButNoNewRecordOrUnrelatedResult() {
        service.execute(progress(1), allowed, () -> 4);
        jdbc.update("UPDATE handover_tasks SET status = 'COMPLETED' WHERE id = 1");
        assertThat(service.execute(progress(1), allowed, () -> { throw new AssertionError(); }))
                .isEqualTo(new IdempotencyService.Result(4, true));
        assertDenied(IdempotencyRequest.progress(1, UUID.randomUUID().toString(),
                json.createObjectNode().put("type", "COMPLETE")), "WORK_COMPLETED");
        jdbc.update("UPDATE idempotency_keys SET result_progress_log_id = 5");
        assertDenied(progress(1), "REQUEST_FORBIDDEN");
    }

    @Test
    void cleanupKeepsMemberKeysLiveTokensAndRecentClaims() {
        service.execute(start(1), allowed, () -> 2);
        service.execute(IdempotencyRequest.end(1, "ho_a", key), allowed, () -> 1);
        service.execute(progress(1), allowed, () -> 4);
        service.execute(progress(2), allowed, () -> 5);
        jdbc.update("UPDATE idempotency_keys SET created_at = '2026-11-01'");
        jdbc.update("UPDATE task_access_tokens SET expires_at = '2026-12-02 00:00:00.000001' WHERE id = 1");
        assertThat(cleanup.deleteExpiredBatch()).isZero();
        jdbc.update("UPDATE task_access_tokens SET expires_at = '2026-12-02' WHERE id = 1");
        jdbc.update("UPDATE idempotency_keys SET created_at = '2026-12-03' WHERE actor_type = 'TASK_LINK' AND actor_id = 1");
        assertThat(cleanup.deleteExpiredBatch()).isZero();
        jdbc.update("UPDATE idempotency_keys SET created_at = '2026-12-02'");
        assertThat(cleanup.deleteExpiredBatch()).isOne();
        assertThat(cleanup.deleteExpiredBatch()).isZero();
        assertDenied(progress(1), "ACCESS_ENDED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_keys", Integer.class)).isEqualTo(3);
        assertThat(service.execute(progress(2), allowed, () -> { throw new AssertionError(); }).replayed()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_progress_logs", Integer.class)).isEqualTo(2);
    }

    @Test
    void cleanupSkipsLockedClaimAndCatchesUpInBoundedBatches() {
        service.execute(progress(1), allowed, () -> 4);
        service.execute(progress(2), allowed, () -> 5);
        jdbc.update("UPDATE idempotency_keys SET created_at = '2026-11-01'");
        jdbc.update("UPDATE task_access_tokens SET revoked_at = '2026-12-02'");
        try (var pool = Executors.newSingleThreadExecutor()) {
            new TransactionTemplate(manager).executeWithoutResult(tx -> {
                // actor_id 단독 조회는 전체 테이블을 잠글 수 있어 실제 요청처럼 한 키만 잠근다.
                Long id = jdbc.queryForObject("SELECT id FROM idempotency_keys WHERE actor_id = 1", Long.class);
                jdbc.queryForObject("SELECT id FROM idempotency_keys WHERE id = ? FOR UPDATE", Long.class, id);
                try {
                    assertThat(pool.submit(cleanup::deleteExpiredBatch).get(10, TimeUnit.SECONDS)).isOne();
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
                assertThat(jdbc.queryForObject("SELECT actor_id FROM idempotency_keys FOR UPDATE", Long.class)).isOne();
            });
        }
        assertThat(cleanup.deleteExpiredBatch()).isOne();
        assertThat(cleanup.deleteExpiredBatch()).isZero();
    }

    @Test
    void sameKeyCompetingBodiesCannotBothCommit() throws Exception {
        var start = new CountDownLatch(1);
        var calls = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.function.IntFunction<Callable<String>> submit = version -> () -> {
                start.await();
                try {
                    service.execute(start(version), allowed, () -> {
                        calls.incrementAndGet();
                        return 2;
                    });
                    return "created";
                } catch (IdempotencyException failure) {
                    return failure.getCode().name();
                }
            };
            var first = pool.submit(submit.apply(1));
            var second = pool.submit(submit.apply(2));
            start.countDown();
            assertThat(java.util.List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("created", "IDEMPOTENCY_KEY_REUSED");
        }
        assertThat(calls.get()).isOne();
    }

    @Test
    void concurrentRequestsExecuteBusinessOperationOnce() throws Exception {
        var ready = new CountDownLatch(2);
        var startSignal = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var request = start(1);
        Callable<IdempotencyService.Result> run = () -> {
            ready.countDown();
            if (!startSignal.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("시작 신호 대기 시간 초과");
            }
            return service.execute(request, allowed, () -> {
                calls.incrementAndGet();
                jdbc.update("INSERT INTO test_reservations VALUES (2)");
                return 2;
            });
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(run);
            var second = pool.submit(run);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            startSignal.countDown();
            assertThat(java.util.List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(new IdempotencyService.Result(2, false),
                            new IdempotencyService.Result(2, true));
        }
        assertThat(calls.get()).isOne();
    }
}
