package com.lifekit.backend.work.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.work.dto.WorkResponse.SharedField;
import com.lifekit.backend.work.repository.TaskWorkRepository.Snapshot;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/work/references.sql")
class TaskWorkIntegrationTest {

    private static final LocalDateTime END = LocalDateTime.of(2027, 1, 24, 15, 0);
    private static final LocalDateTime NOW = END.minusHours(1);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///task_work");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired TaskWorkService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired PlatformTransactionManager manager;
    @MockitoBean Clock clock;

    @MockitoBean SnapshotDecryptor decryptor;

    // #44 병합 전에는 테스트 DB에서만 토큰 식별과 열람 성공 기록을 대체한다.
    @TestConfiguration
    static class AccessConfig {
        @Bean
        WorkAccess workAccess(JdbcTemplate jdbc, PlatformTransactionManager manager) {
            return new WorkAccess() {
                @Override
                public <T> T readSharedInfo(long tokenId, LongFunction<T> reader) {
                    return new TransactionTemplate(manager).execute(tx -> {
                        var ids = jdbc.queryForList("SELECT handover_task_id FROM task_access_tokens WHERE id=?",
                                Long.class, tokenId);
                        if (ids.isEmpty()) {
                            throw new WorkException(WorkException.Code.INVALID_LINK);
                        }
                        T result = reader.apply(ids.getFirst());
                        jdbc.update("INSERT INTO test_reads VALUES (?)", tokenId);
                        return result;
                    });
                }
            };
        }
    }

    @BeforeEach
    void prepare() {
        when(clock.instant()).thenReturn(NOW.toInstant(ZoneOffset.UTC));
        when(decryptor.decrypt(any())).thenAnswer(call -> {
            Snapshot snapshot = call.getArgument(0);
            return new SharedField("항목-" + snapshot.uid(), "값-" + snapshot.uid());
        });
        jdbc.update("DELETE FROM test_reads");
        jdbc.update("DELETE FROM task_progress_logs");
        jdbc.update("DELETE FROM handover_task_fields");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("UPDATE handovers SET status='ACTIVE', delegation_id=1, initiated_by=12");
        jdbc.update("UPDATE delegations SET status='ACTIVE', owner_id=11, delegate_id=12");
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, handover_recipient_id, title, status, share_until)
                VALUES (1, 'task_a', 1, '첫 업무', 'ACCEPTED', ?), (2, 'task_b', 1, '둘째 업무', 'ACCEPTED', ?)
                """, END, END);
        jdbc.update("INSERT INTO task_access_tokens VALUES (31, 1, ?, NULL), (32, 2, ?, NULL)",
                END.minusMinutes(10), END);
        jdbc.update("""
                INSERT INTO handover_task_fields VALUES
                (2, 1, 11, 'b', 'label-b', 'value-b'), (1, 1, NULL, 'a', 'label-a', 'value-a'),
                (3, 2, 12, 'c', 'label-c', 'value-c')
                """);
        jdbc.update("""
                INSERT INTO task_progress_logs VALUES
                (3, 1, 'NOTE', '둘', ?), (1, 1, 'COMPLETE', NULL, ?),
                (2, 1, 'NOTE', '하나', ?), (4, 2, 'NOTE', '별도 기록', ?)
                """, NOW, NOW.plusMinutes(1), NOW, NOW);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACCEPTED", "IN_PROGRESS", "COMPLETED"})
    void returnsOnlyAssignedSnapshotsAndSortedRecords(String status) {
        jdbc.update("UPDATE handover_tasks SET status=? WHERE id=1", status);
        var before = jdbc.queryForMap("SELECT * FROM handover_tasks WHERE id=1");
        var work = service.read(31);
        assertThat(work.sharedInfo()).containsExactly(
                new SharedField("항목-a", "값-a"), new SharedField("항목-b", "값-b"));
        verify(decryptor).decrypt(new Snapshot("a", "label-a", "value-a"));
        verify(decryptor).decrypt(new Snapshot("b", "label-b", "value-b"));
        verifyNoMoreInteractions(decryptor);

        var body = json.readTree(json.writeValueAsString(work));
        assertThat(body.size()).isEqualTo(6);
        assertThat(body.get("requestId").asString()).isEqualTo("task_a");
        assertThat(body.get("title").asString()).isEqualTo("첫 업무");
        assertThat(body.get("status").asString()).isEqualTo(status);
        assertThat(body.get("expiresAt").asString()).isEqualTo("2027-01-25T00:00:00+09:00");
        assertThat(body.get("sharedInfo").get(0).size()).isEqualTo(2);
        var records = body.get("records");
        assertThat(records.size()).isEqualTo(3);
        assertThat(records.get(0).get("createdAt").asString()).isEqualTo("2027-01-24T23:00:00+09:00");
        assertThat(records.get(0).get("note").asString()).isEqualTo("하나");
        assertThat(records.get(1).get("note").asString()).isEqualTo("둘");
        assertThat(records.get(2).get("type").asString()).isEqualTo("COMPLETE");
        assertThat(records.get(2).has("note")).isFalse();
        assertThat(body.toString()).doesNotContain("label-a", "value-a", "별도 기록");
        assertThat(service.read(31)).isEqualTo(work);
        assertThat(jdbc.queryForMap("SELECT * FROM handover_tasks WHERE id=1")).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_reads", Integer.class)).isEqualTo(2);
    }

    @Test
    void scopesDirectOwnerHandoverAndHandlesEmptyLists() {
        jdbc.update("UPDATE handovers SET delegation_id=NULL, initiated_by=11");
        assertThat(service.read(32).sharedInfo()).containsExactly(new SharedField("항목-c", "값-c"));
        jdbc.update("DELETE FROM handover_task_fields WHERE handover_task_id=2");
        jdbc.update("DELETE FROM task_progress_logs WHERE handover_task_id=2");
        var work = service.read(32);
        assertThat(work.sharedInfo()).isEmpty();
        assertThat(work.records()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "REJECTED", "UNKNOWN"})
    void blocksBeforeDecryption(String status) {
        jdbc.update("UPDATE handover_tasks SET status=? WHERE id=1", status);
        assertThatThrownBy(() -> service.read(31)).isInstanceOf(WorkException.class).hasMessage("REQUEST_FORBIDDEN");
        verifyNoInteractions(decryptor);
    }

    @Test
    void partialDecryptionCannotProduceSuccessfulRead() {
        doThrow(new IllegalStateException("value-b")).when(decryptor).decrypt(new Snapshot("b", "label-b", "value-b"));
        assertThatThrownBy(() -> service.read(31)).hasMessage("INTERNAL_ERROR").hasNoCause();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_reads", Integer.class)).isZero();
    }

    @Test
    void rejectsExpiryDuringDecryption() {
        doAnswer(call -> {
            when(clock.instant()).thenReturn(END.minusMinutes(10).toInstant(ZoneOffset.UTC));
            return new SharedField("항목", "값");
        }).when(decryptor).decrypt(any());
        assertEnded();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_reads", Integer.class)).isZero();
    }

    @Test
    void rejectsUnknownToken() {
        assertThatThrownBy(() -> service.read(99)).isInstanceOf(WorkException.class)
                .hasMessage("INVALID_LINK");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE handover_tasks SET status='EXPIRED'",
            "UPDATE handover_tasks SET status='REVOKED'",
            "UPDATE handovers SET status='ENDED'",
            "UPDATE handovers SET delegation_id=NULL",
            "UPDATE delegations SET status='REVOKED'",
            "UPDATE delegations SET owner_id=12",
            "UPDATE delegations SET delegate_id=11",
            "UPDATE task_access_tokens SET revoked_at=NOW()",
            "UPDATE task_access_tokens SET expires_at='2027-01-24 14:00:00'",
            "UPDATE handover_tasks SET access_revoked_at=NOW()",
            "UPDATE handover_tasks SET share_until='2027-01-24 14:00:00'"
    })
    void checksAccessAgainOnEveryRead(String change) {
        service.read(31);
        clearInvocations(decryptor);
        jdbc.update(change);
        assertEnded();
        verifyNoInteractions(decryptor);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ENDED", "COMPLETED", "REVOKED"})
    void readsLatestCommitEvenInsideAnOlderTransaction(String status) {
        // 외부 트랜잭션에 이전 스냅샷이 남아 있어도 종료·회수 또는 완료 커밋을 반영해야 한다.
        try (var writer = Executors.newSingleThreadExecutor()) {
            new TransactionTemplate(manager).executeWithoutResult(tx -> {
                jdbc.queryForList("SELECT status FROM handovers");
                jdbc.queryForList("SELECT status FROM handover_tasks");
                var update = writer.submit(() -> "ENDED".equals(status)
                        ? jdbc.update("UPDATE handovers SET status='ENDED'")
                        : jdbc.update("UPDATE handover_tasks SET status=? WHERE id=1", status));
                assertThat(update).succeedsWithin(10, TimeUnit.SECONDS);
                if (!"COMPLETED".equals(status)) {
                    assertEnded();
                } else {
                    assertThat(service.read(31).status().name()).isEqualTo(status);
                }
                tx.setRollbackOnly();
            });
        }
    }

    private void assertEnded() {
        assertThatThrownBy(() -> service.read(31)).isInstanceOf(WorkException.class)
                .hasMessage("ACCESS_ENDED");
    }
}
