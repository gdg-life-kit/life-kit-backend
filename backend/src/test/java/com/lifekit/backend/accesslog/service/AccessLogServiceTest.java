package com.lifekit.backend.accesslog.service;

import static com.lifekit.backend.accesslog.service.AccessLogException.Code.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lifekit.backend.accesslog.entity.AccessAction;
import com.lifekit.backend.accesslog.entity.AccessLog;
import com.lifekit.backend.accesslog.repository.AccessLogRepository;
import com.lifekit.backend.work.service.WorkAccess;
import com.lifekit.backend.work.service.WorkException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {
        "spring.flyway.locations=classpath:db/migration",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///accesslog",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.datasource.username=test",
        "spring.datasource.password=test",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS,
        scripts = "/accesslog/references.sql")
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
        jdbc.update("DELETE FROM delegations");
        jdbc.update("""
                INSERT INTO delegations(id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
                VALUES (7, 'dg_test', 11, 12, 'delegate', 'ACTIVE', NOW(), NOW())
                """);
        jdbc.update("""
                INSERT INTO handovers(id, public_id, owner_id, initiated_by, delegation_id, handover_type, situation)
                VALUES (1, 'ho_test', 11, 12, 7, 'DELEGATE', 'EMERGENCY')
                """);
        jdbc.update("""
                INSERT INTO handover_recipients(id, handover_id, contact_id, recipient_name, recipient_phone_number)
                VALUES (2, 1, 1, 'recipient', 'dummy')
                """);
        jdbc.update("""
                INSERT INTO handover_tasks(id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
                VALUES (3, 'rq_a', 2, 1, 'first', 'ACCEPTED', ?), (4, 'rq_b', 2, 2, 'second', 'COMPLETED', ?)
                """, NOW.plusDays(1), NOW.plusDays(1));
        jdbc.update("""
                INSERT INTO task_access_tokens(id, handover_task_id, token_hash, created_at, expires_at)
                VALUES (5, 3, SHA2(UUID(),256), ?, ?), (6, 4, SHA2(UUID(),256), ?, ?)
                """, NOW.minusDays(1), NOW.plusDays(1), NOW.minusDays(1), NOW.plusDays(1));
    }

    @Test
    void referencedDelegationCannotDisappear() {
        // V11에서는 연결 삭제로 참조가 끊기기 전에 DB가 요청을 거절한다.
        assertThatThrownBy(() -> jdbc.update("DELETE FROM delegations WHERE id=7"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @ParameterizedTest
    @EnumSource(WorkException.Code.class)
    void workReaderFailurePreservesOnlyItsCodeAndCommitsOneFailedAttempt(WorkException.Code code) {
        WorkAccess work = new LoggedWorkAccess(service);
        assertThatThrownBy(() -> work.readSharedInfo(5, task -> {
            assertThat(task).isEqualTo(3);
            throw new WorkException(code);
        })).isInstanceOf(WorkException.class).hasMessage(code.name()).hasNoCause();
        assertThat(service.history(3)).singleElement().matches(log -> !log.isSuccess());
    }

    @Test
    void workAccessReturnsOnlyAfterCommitAndDoesNotReadOnDenial() {
        WorkAccess work = new LoggedWorkAccess(service);
        assertThat(work.<Long>readSharedInfo(5, task -> task)).isEqualTo(3L);
        assertThat(service.history(3)).singleElement().matches(AccessLog::isSuccess);
        jdbc.update("UPDATE handover_tasks SET status='PENDING' WHERE id=3");
        assertThatThrownBy(() -> work.readSharedInfo(5, task -> { throw new AssertionError(); }))
                .isInstanceOf(WorkException.class).hasMessage("REQUEST_FORBIDDEN");
        assertThat(service.history(3)).extracting(AccessLog::isSuccess).containsExactly(false, true);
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

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE delegations SET status='REVOKED'",
            "UPDATE delegations SET owner_id=99",
            "UPDATE delegations SET delegate_id=99",
            "UPDATE handovers SET delegation_id=NULL"
    })
    void brokenDelegationStillRecordsIdentifiableDenial(String sql) {
        jdbc.update(sql);
        assertThatThrownBy(() -> service.readSharedInfo(5, id -> { throw new AssertionError(); }))
                .isInstanceOf(AccessLogException.class).hasMessage(ACCESS_ENDED.name());
        assertDeniedOnce();
    }

    @Test
    void ownerCanStartWithoutDelegation() {
        jdbc.update("UPDATE handovers SET delegation_id=NULL, initiated_by=owner_id");
        assertThat(service.<Long>readSharedInfo(5, id -> id)).isEqualTo(3L);
        assertThat(service.history(3)).singleElement().matches(AccessLog::isSuccess);
    }

    @ParameterizedTest
    @ValueSource(strings = {"token", "task"})
    void expiryWhileReadingDiscardsResponseAndLogsFailure(String source) {
        if (source.equals("token")) {
            jdbc.update("UPDATE task_access_tokens SET expires_at=? WHERE id=5", NOW);
        } else {
            jdbc.update("UPDATE handover_tasks SET share_until=? WHERE id=3", NOW);
        }
        var clock = mock(Clock.class);
        var deadline = NOW.toInstant(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(deadline.minusNanos(1000), deadline);
        var timed = new AccessLogService(repository, manager, clock);
        var reads = new AtomicInteger();
        assertThatThrownBy(() -> timed.readSharedInfo(5, id -> reads.incrementAndGet()))
                .isInstanceOf(AccessLogException.class).hasMessage(ACCESS_ENDED.name());
        assertThat(reads.get()).isOne();
        assertDeniedOnce();
    }

    @Test
    void rollbackOnlyReaderCannotLeakResultOrEraseAttempt() {
        assertThatThrownBy(() -> service.readSharedInfo(5, id -> {
            new TransactionTemplate(manager).executeWithoutResult(tx -> tx.setRollbackOnly());
            return "not-for-response";
        })).isInstanceOf(AccessLogException.class).hasMessage(INTERNAL_ERROR.name()).hasNoCause();
        assertDeniedOnce();
    }

    @Test
    void readerDenialKeepsPolicyCodeAfterRollback() {
        assertThatThrownBy(() -> service.readSharedInfo(5, id -> {
            throw new AccessLogException(ACCESS_ENDED);
        })).isInstanceOf(AccessLogException.class).hasMessage(ACCESS_ENDED.name());
        assertDeniedOnce();
    }

    @Test
    void failedDenialInsertReturnsInternalErrorWithoutData() {
        jdbc.execute("ALTER TABLE access_logs ADD CONSTRAINT require_success CHECK (success = 1)");
        try {
            assertThatThrownBy(() -> service.readSharedInfo(5, id -> {
                throw new AccessLogException(REQUEST_FORBIDDEN);
            })).isInstanceOf(AccessLogException.class).hasMessage(INTERNAL_ERROR.name()).hasNoCause();
            assertThat(service.history(3)).isEmpty();
        } finally {
            jdbc.execute("ALTER TABLE access_logs DROP CHECK require_success");
        }
    }

    @Test
    void seesDelegationRevokedAfterOuterSnapshot() throws Exception {
        try (var pool = Executors.newSingleThreadExecutor()) {
            new TransactionTemplate(manager).executeWithoutResult(tx -> {
                assertThat(jdbc.queryForObject("SELECT status FROM delegations WHERE id=7", String.class))
                        .isEqualTo("ACTIVE");
                var change = pool.submit(() -> jdbc.update("UPDATE delegations SET status='REVOKED' WHERE id=7"));
                try {
                    assertThat(change.get(10, TimeUnit.SECONDS)).isOne();
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                assertThatThrownBy(() -> service.readSharedInfo(5, id -> { throw new AssertionError(); }))
                        .isInstanceOf(AccessLogException.class).hasMessage(ACCESS_ENDED.name());
                tx.setRollbackOnly();
            });
        }
        assertDeniedOnce();
    }

    @Test
    void expiryDuringCommitSuppressesResponseWithoutDuplicatingTheAudit() {
        var clock = mock(Clock.class);
        var before = NOW.toInstant(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(before, before, before.plusSeconds(86400));
        var timed = new AccessLogService(repository, manager, clock);
        assertThatThrownBy(() -> timed.readSharedInfo(5, id -> id))
                .isInstanceOf(AccessLogException.class).hasMessage(ACCESS_ENDED.name());
        // 커밋 전 이미 허용된 서버 열람은 보존하고, 뒤늦게 응답이 차단돼도 이력을 덮어쓰지 않는다.
        assertThat(service.history(3)).singleElement().matches(AccessLog::isSuccess);
    }

    @Test
    void holdsLocksAgainstClosureRevocationAndExpiryWhileReading() {
        try (var pool = Executors.newSingleThreadExecutor()) {
            service.readSharedInfo(5, id -> {
                // NOWAIT로 다른 연결의 배타 잠금 충돌을 확인한다. 임의 시간 대기에 의존하지 않는다.
                for (String table : List.of("delegations", "handovers", "handover_tasks", "task_access_tokens")) {
                    var attempt = pool.submit(() -> new TransactionTemplate(manager).execute(tx ->
                            jdbc.execute((ConnectionCallback<Integer>) connection -> {
                                try (var statement = connection.createStatement()) {
                                    statement.executeQuery("SELECT id FROM " + table + " FOR UPDATE NOWAIT");
                                    return 0;
                                } catch (SQLException failure) {
                                    return failure.getErrorCode();
                                }
                            })));
                    try {
                        assertThat(attempt.get(10, TimeUnit.SECONDS)).as(table).isEqualTo(3572);
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
                return id;
            });
        }
        assertThat(service.history(3)).singleElement().matches(AccessLog::isSuccess);
    }

    private void assertDeniedOnce() {
        assertThat(service.history(3)).singleElement().satisfies(log -> {
            assertThat(log.isSuccess()).isFalse();
            assertThat(log.getAccessTokenId()).isEqualTo(5L);
        });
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
