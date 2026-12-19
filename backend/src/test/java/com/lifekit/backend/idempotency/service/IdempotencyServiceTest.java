package com.lifekit.backend.idempotency.service;

import static org.assertj.core.api.Assertions.*;

import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        "CREATE TABLE handovers (id BIGINT PRIMARY KEY)",
        "CREATE TABLE task_progress_logs (id BIGINT PRIMARY KEY)",
        "INSERT INTO handovers VALUES (1),(2),(3)",
        "INSERT INTO task_progress_logs VALUES (4),(5)",
        "CREATE TABLE test_reservations (id BIGINT PRIMARY KEY)"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "file:db/pending/create_idempotency_keys.sql")
class IdempotencyServiceTest {

    // 동시 요청마다 별도 트랜잭션을 사용하므로 테스트 클래스에 @Transactional을 적용하지 않는다.
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///idempotency");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired IdempotencyService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    private final String key = UUID.randomUUID().toString();
    private final Runnable allowed = () -> {};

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
        assertThat(service.execute(start(1), allowed, () -> 1).replayed()).isFalse();
        assertThatThrownBy(() -> service.execute(start(2), allowed, () -> 2))
                .isInstanceOf(IdempotencyException.class).hasMessage("IDEMPOTENCY_KEY_REUSED");
        assertThat(service.execute(start(1), allowed, () -> 2))
                .isEqualTo(new IdempotencyService.Result(1, true));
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
