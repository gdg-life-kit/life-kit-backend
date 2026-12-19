package com.lifekit.backend.accesslog.service;

import static com.lifekit.backend.accesslog.service.AccessLogException.Code.*;
import static org.assertj.core.api.Assertions.*;

import com.lifekit.backend.accesslog.entity.AccessAction;
import com.lifekit.backend.accesslog.entity.AccessLog;
import com.lifekit.backend.accesslog.repository.AccessLogRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///accesslog",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.datasource.username=test",
        "spring.datasource.password=test",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.flyway.enabled=true"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS,
        scripts = {"/accesslog/references.sql", "file:db/pending/create_access_logs.sql"})
class AccessLogServiceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 19, 15, 0);
    @Autowired JdbcTemplate jdbc;
    @Autowired AccessLogRepository repository;
    @Autowired PlatformTransactionManager manager;
    private AccessLogService service;

    @BeforeEach
    void setUp() {
        service = new AccessLogService(repository, manager, Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
        jdbc.update("DELETE FROM access_logs");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("DELETE FROM handover_recipients");
        jdbc.update("DELETE FROM handovers");
        jdbc.update("INSERT INTO handovers VALUES (1, 'ACTIVE')");
        jdbc.update("INSERT INTO handover_recipients VALUES (2, 1)");
        jdbc.update("""
                INSERT INTO handover_tasks VALUES
                (3, 2, 'ACCEPTED', ?, NULL), (4, 2, 'COMPLETED', ?, NULL)
                """, NOW.plusDays(1), NOW.plusDays(1));
        jdbc.update("INSERT INTO task_access_tokens VALUES (5, 3, ?, NULL), (6, 4, ?, NULL)",
                NOW.plusDays(1), NOW.plusDays(1));
    }

    @Test
    void repeatedReadsAreOrderedAndSeparatedByTask() {
        assertThat(service.<Long>readSharedInfo(5, id -> id)).isEqualTo(3L);
        service.readSharedInfo(6, id -> id);
        service.readSharedInfo(5, id -> id);
        var history = service.history(3);
        assertThat(history).hasSize(2).allSatisfy(log -> {
            assertThat(log.getAccessTokenId()).isEqualTo(5L);
            assertThat(log.getAction()).isEqualTo(AccessAction.READ_SHARED_INFO);
            assertThat(log.isSuccess()).isTrue();
            assertThat(log.getAccessedAt()).isEqualTo(NOW);
        });
        assertThat(history.getFirst().getId()).isGreaterThan(history.getLast().getId());
        assertThat(service.history(4)).singleElement().extracting(AccessLog::getAccessTokenId).isEqualTo(6L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "REJECTED"})
    void forbiddenReadsAreRecordedEvenIfOuterRequestRollsBack(String status) {
        jdbc.update("UPDATE handover_tasks SET status = ? WHERE id = 3", status);
        assertThatThrownBy(() -> new TransactionTemplate(manager).executeWithoutResult(tx ->
                service.readSharedInfo(5, id -> { throw new AssertionError(); })))
                .isInstanceOf(AccessLogException.class).hasMessage(REQUEST_FORBIDDEN.name());
        assertThat(service.history(3)).singleElement().matches(log -> !log.isSuccess());
    }

    @Test
    void unknownTokenNeverReadsOrWrites() {
        assertThatThrownBy(() -> service.readSharedInfo(99, id -> { throw new AssertionError(); }))
                .isInstanceOf(AccessLogException.class).hasMessage(INVALID_LINK.name());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM access_logs", Integer.class)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE handovers SET status = 'ENDED'",
            "UPDATE handover_tasks SET status = 'EXPIRED'",
            "UPDATE handover_tasks SET status = 'REVOKED'",
            "UPDATE task_access_tokens SET revoked_at = '2026-12-19 15:00:00'",
            "UPDATE handover_tasks SET access_revoked_at = '2026-12-19 15:00:00'",
            "UPDATE task_access_tokens SET expires_at = '2026-12-19 15:00:00'",
            "UPDATE handover_tasks SET share_until = '2026-12-19 15:00:00'"
    })
    void accessEndsImmediatelyAndEarlierHistorySurvives(String change) {
        jdbc.update("UPDATE handover_tasks SET status = 'IN_PROGRESS', share_until = ?", NOW.plusNanos(1000));
        service.readSharedInfo(5, id -> id);
        jdbc.update(change);
        assertThatThrownBy(() -> service.readSharedInfo(5, id -> { throw new AssertionError(); }))
                .isInstanceOf(AccessLogException.class).hasMessage(ACCESS_ENDED.name());
        assertThat(service.history(3)).extracting(AccessLog::isSuccess).containsExactly(false, true);
    }

    @Test
    void rejectsMismatchedOrMissingReferences() {
        assertThatThrownBy(() -> new TransactionTemplate(manager).executeWithoutResult(tx ->
                repository.saveAndFlush(new AccessLog(99, 5, true, NOW))))
                .isInstanceOf(DataIntegrityViolationException.class);
        for (long token : new long[] {6, 99}) {
            assertThatThrownBy(() -> new TransactionTemplate(manager).executeWithoutResult(tx ->
                    repository.saveAndFlush(new AccessLog(3, token, true, NOW))))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(service.history(3)).isEmpty();
    }

    @Test
    void storageFailurePreventsReturningTheResult() {
        // 일회용 DB에서만 성공 기록 INSERT를 거부해 관리자 권한 없이 실제 저장 실패를 재현한다.
        jdbc.execute("ALTER TABLE access_logs ADD CONSTRAINT reject_access CHECK (success = 0)");
        var read = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            assertThatThrownBy(() -> service.readSharedInfo(5, id -> {
                read.set(true);
                return id;
            })).isInstanceOf(AccessLogException.class).hasMessage(INTERNAL_ERROR.name());
            assertThat(read.get()).isTrue();
            assertThat(service.history(3)).isEmpty();
        } finally {
            jdbc.execute("ALTER TABLE access_logs DROP CHECK reject_access");
        }
    }

    @Test
    void failedReadDoesNotPersistOrExposePayload() {
        assertThatThrownBy(() -> service.readSharedInfo(5, id -> { throw new IllegalStateException("marker"); }))
                .isInstanceOf(AccessLogException.class).hasMessage(INTERNAL_ERROR.name()).hasNoCause();
        assertThat(service.history(3)).singleElement().matches(log -> !log.isSuccess());
        assertThat(jdbc.queryForList("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = DATABASE() AND table_name = 'access_logs'
                """, String.class)).containsExactlyInAnyOrder("id", "handover_task_id", "access_token_id",
                "actor_user_id", "action", "success", "accessed_at");
    }

    @Test
    void concurrentReadsEachProduceOneRecord() throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Long> read = () -> {
                barrier.await(10, TimeUnit.SECONDS);
                return service.readSharedInfo(5, id -> id);
            };
            var first = pool.submit(read);
            var second = pool.submit(read);
            assertThat(first.get(20, TimeUnit.SECONDS)).isEqualTo(3L);
            assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(3L);
        }
        assertThat(service.history(3)).hasSize(2).allMatch(AccessLog::isSuccess);
    }
}
