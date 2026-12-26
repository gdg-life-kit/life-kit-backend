package com.lifekit.backend.work.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.life.service.LifeEncryptionService;
import com.lifekit.backend.work.dto.WorkResponse.SharedField;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@Import(WorkAccessTestConfig.class)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {"/link/participants.sql", "/work/references.sql"})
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

    @Autowired LifeEncryptionService encryption;
    @MockitoSpyBean SnapshotDecryptor decryptor;

    private void saveField(int id, long taskId, Long original, String name) {
        var uid = UUID.randomUUID().toString();
        var prefix = "handover:" + taskId + ":" + uid + ":";
        jdbc.update("INSERT INTO handover_task_fields(id, handover_task_id, life_entry_id, snapshot_uid, label_ciphertext, value_ciphertext) VALUES (?, ?, ?, ?, ?, ?)", id, taskId, original, uid,
                encryption.encrypt("항목-" + name, prefix + "label"), encryption.encrypt("값-" + name, prefix + "value"));
    }

    @BeforeEach
    void prepare() {
        when(clock.instant()).thenReturn(NOW.toInstant(ZoneOffset.UTC));
        jdbc.update("DELETE FROM test_reads");
        jdbc.update("DELETE FROM task_progress_logs");
        jdbc.update("DELETE FROM handover_task_fields");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("UPDATE handovers SET status='ACTIVE', delegation_id=1, initiated_by=12");
        jdbc.update("UPDATE delegations SET status='ACTIVE', owner_id=11, delegate_id=12");
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
                VALUES (1, 'task_a', 1, 1, '첫 업무', 'ACCEPTED', ?), (2, 'task_b', 1, 2, '둘째 업무', 'ACCEPTED', ?)
                """, END, END);
        jdbc.update("""
                INSERT INTO task_access_tokens(id, handover_task_id, token_hash, created_at, expires_at) VALUES
                (31, 1, SHA2(UUID(),256), '2027-01-01', ?), (32, 2, SHA2(UUID(),256), '2027-01-01', ?)
                """, END.minusMinutes(10), END);
        saveField(2, 1, 11L, "b");
        saveField(1, 1, null, "a");
        saveField(3, 2, 12L, "c");
        jdbc.update("""
                INSERT INTO task_progress_logs(id, handover_task_id, record_type, content, previous_status, changed_status, created_at) VALUES
                (3, 1, 'NOTE', '둘', 'ACCEPTED', 'IN_PROGRESS', ?), (1, 1, 'COMPLETE', NULL, 'IN_PROGRESS', 'COMPLETED', ?),
                (2, 1, 'NOTE', '하나', 'ACCEPTED', 'IN_PROGRESS', ?), (4, 2, 'NOTE', '별도 기록', 'ACCEPTED', 'IN_PROGRESS', ?)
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
        verify(decryptor, times(2)).decrypt(argThat(field -> field.taskId() == 1));
        verifyNoMoreInteractions(decryptor);

        var body = json.readTree(json.writeValueAsString(work));
        assertThat(body.size()).isEqualTo(6);
        assertThat(body.get("requestId").asString()).isEqualTo("task_a");
        assertThat(body.get("title").asString()).isEqualTo("첫 업무");
        assertThat(body.get("status").asString()).isEqualTo(status);
        assertThat(body.get("expiresAt").asString()).isEqualTo("2027-01-24T23:50:00+09:00");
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

    @Test
    void databaseRejectsUnknownStatus() {
        // V11은 허용되지 않은 상태가 저장되는 시점에 차단한다.
        assertThatThrownBy(() -> jdbc.update("UPDATE handover_tasks SET status='UNKNOWN' WHERE id=1"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class)
                .rootCause().isInstanceOfSatisfying(java.sql.SQLException.class,
                        ex -> assertThat(ex.getErrorCode()).isEqualTo(3819));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "REJECTED"})
    void blocksBeforeDecryption(String status) {
        jdbc.update("UPDATE handover_tasks SET status=? WHERE id=1", status);
        assertThatThrownBy(() -> service.read(31)).isInstanceOf(WorkException.class).hasMessage("REQUEST_FORBIDDEN");
        verifyNoInteractions(decryptor);
    }

    @Test
    void partialDecryptionCannotProduceSuccessfulRead() {
        jdbc.update("UPDATE handover_task_fields SET value_ciphertext=label_ciphertext WHERE id=2");
        assertThatThrownBy(() -> service.read(31)).hasMessage("INTERNAL_ERROR").hasNoCause();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_reads", Integer.class)).isZero();
    }

    @Test
    void movedSnapshotCannotBeReadByAnotherTask() {
        jdbc.update("UPDATE handover_task_fields SET handover_task_id=2 WHERE id=1");
        assertThatThrownBy(() -> service.read(32)).hasMessage("INTERNAL_ERROR").hasNoCause();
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
            "UPDATE delegations SET owner_id=99",
            "UPDATE delegations SET delegate_id=99",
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
