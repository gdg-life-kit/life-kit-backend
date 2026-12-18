package com.lifekit.backend.handover.repository;

import static org.junit.jupiter.api.Assertions.*;

import com.lifekit.backend.handover.entity.Handover;
import com.lifekit.backend.handover.entity.HandoverRecipient;
import com.lifekit.backend.handover.entity.HandoverTask;
import com.lifekit.backend.handover.entity.HandoverTaskField;
import com.lifekit.backend.handover.entity.HandoverTaskStatus;
import com.lifekit.backend.handover.entity.ProgressRecordType;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        // V1 병합 전 브랜치에서도 동일한 회원 입력으로 외래 키를 검증한다.
        """
        CREATE TABLE IF NOT EXISTS users (
            id BIGINT PRIMARY KEY, public_id VARCHAR(64), name VARCHAR(50), phone_number VARCHAR(20),
            account_type VARCHAR(20), created_at DATETIME(6), updated_at DATETIME(6)
        );
        """,
        "CREATE TABLE delegations (id BIGINT PRIMARY KEY)",
        "CREATE TABLE contacts (id BIGINT PRIMARY KEY)",
        "CREATE TABLE task_templates (id BIGINT PRIMARY KEY)",
        "CREATE TABLE life_entries (id BIGINT PRIMARY KEY)"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "file:db/pending/create_handover_tables.sql")
class HandoverRepositoryTest {

    // 외부 테이블을 포함한 검증은 개발 DB와 격리된 일회성 MySQL에서 수행한다.
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///handover");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    }

    @Autowired HandoverRepository handovers;
    @Autowired HandoverRecipientRepository recipients;
    @Autowired HandoverTaskRepository tasks;
    @Autowired HandoverTaskFieldRepository fields;
    @Autowired TaskProgressLogRepository logs;
    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;

    private final LocalDateTime now = LocalDateTime.of(2026, 12, 18, 1, 0);
    private Handover handover;
    private HandoverRecipient recipient;
    private HandoverTask task;

    @BeforeEach
    void setUp() {
        jdbc.update("""
                INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
                VALUES (1, 'u_owner', '소유자', 'dummy-owner', 'GENERAL', NOW(), NOW()),
                       (2, 'u_delegate', '대리인', 'dummy-delegate', 'GENERAL', NOW(), NOW())
                """);
        jdbc.update("INSERT INTO delegations VALUES (3)");
        jdbc.update("INSERT INTO contacts VALUES (4)");
        jdbc.update("INSERT INTO task_templates VALUES (5), (6)");
        jdbc.update("INSERT INTO life_entries VALUES (7)");
        handover = handovers.save(new Handover(1, 2, 3L, "DELEGATE", "EMERGENCY", now));
        recipient = recipients.save(handover.addRecipient(4, "테스트", "dummy", now));
        task = tasks.save(recipient.assign(5, "업무", null, now.plusDays(1), now));
    }

    @Test
    void endPreservesRecordsAndRevokesRemainingTasksAfterReload() {
        tasks.save(recipient.assign(6, "업무2", null, now.plusDays(1), now));
        task.accept(now);
        logs.save(task.record(ProgressRecordType.NOTE, "진행", now));
        logs.save(task.record(ProgressRecordType.COMPLETE, null, now));
        flushAndClear();

        assertEquals(1, handovers.findVisibleTo(1, Set.of()).size());
        assertTrue(handovers.findVisibleTo(2, Set.of()).isEmpty());
        assertTrue(handovers.findVisibleTo(2, Set.of(4L)).isEmpty());
        assertTrue(handovers.findVisibleTo(99, Set.of(3L)).isEmpty());
        assertEquals(1, handovers.findVisibleTo(2, Set.of(3L)).size());
        var active = handovers.findByPublicId(handover.getPublicId()).orElseThrow();
        assertEquals(Set.of(5L, 6L), active.end(2, 3L, now.plusHours(1)));
        flushAndClear();

        assertTrue(handovers.findVisibleTo(2, Set.of(3L)).isEmpty());
        assertEquals(1, handovers.findVisibleTo(1, Set.of()).size());
        assertEquals(1, recipients.findAllByHandoverIdOrderByIdAsc(handover.getId()).size());
        var saved = tasks.findAllByRecipientHandoverIdOrderByIdAsc(handover.getId());
        assertEquals(HandoverTaskStatus.COMPLETED, saved.get(0).getStatus());
        assertEquals(HandoverTaskStatus.REVOKED, saved.get(1).getStatus());
        assertFalse(tasks.findByPublicId(task.getPublicId()).orElseThrow().canReadSharedInfo(now.plusHours(2)));
        var history = logs.findAllByHandoverTaskIdOrderByCreatedAtAscIdAsc(task.getId());
        assertEquals(ProgressRecordType.NOTE, history.get(0).getRecordType());
        assertEquals(ProgressRecordType.COMPLETE, history.get(1).getRecordType());
    }

    @Test
    void staleResponseCannotOverwriteRevocation() {
        // 첫 조회 결과를 분리한 뒤 다른 요청이 먼저 인계를 종료한 상황을 재현한다.
        flushAndClear();
        handovers.findByPublicId(handover.getPublicId()).orElseThrow().end(1, null, now);
        flushAndClear();

        task.accept(now);
        assertThrows(OptimisticLockingFailureException.class, () -> tasks.saveAndFlush(task));
    }

    @Test
    void deletingSourceKeepsSnapshot() {
        task.accept(now);
        UUID uid = UUID.randomUUID();
        fields.saveAndFlush(new HandoverTaskField(task, 7L, uid, "label-cipher", "value-cipher"));
        jdbc.update("DELETE FROM life_entries WHERE id = 7");
        em.clear();

        var snapshot = fields.findReadableForTask(task.getId(), now).getFirst();
        assertNull(snapshot.getLifeEntryId());
        assertEquals(uid.toString(), snapshot.getSnapshotUid());
        assertEquals("label-cipher", snapshot.getLabelCiphertext());
        assertEquals("value-cipher", snapshot.getValueCiphertext());
    }

    @Test
    void sameTemplateCannotBeAssignedTwiceToOneRecipient() {
        assertThrows(DataIntegrityViolationException.class, () ->
                tasks.saveAndFlush(recipient.assign(5, "중복", null, now.plusDays(1), now)));
    }

    @Test
    void onlyOneHandoverCanBeActivePerOwner() {
        assertThrows(DataIntegrityViolationException.class, () ->
                handovers.saveAndFlush(new Handover(1, 2, 3L, "DELEGATE", "EMERGENCY", now)));
    }

    @Test
    void revokingTheMatchingConnectionEndsAccessButKeepsHistory() {
        fields.save(new HandoverTaskField(task, 7L, UUID.randomUUID(), "label", "value"));
        assertTrue(fields.isInActiveHandover(7L));
        assertFalse(fields.isInActiveHandover(8L));
        assertTrue(fields.findReadableForTask(task.getId(), now).isEmpty());
        task.accept(now);
        assertEquals(1, fields.findReadableForTask(task.getId(), now).size());
        assertTrue(fields.findReadableForTask(task.getId(), now.plusDays(1)).isEmpty());
        assertTrue(handovers.findActiveForRevocation(99).isEmpty());
        var active = handovers.findActiveForRevocation(3).orElseThrow();
        assertTrue(active.endOnDelegationRevoked(99, 2, now).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> active.endOnDelegationRevoked(3, 99, now));
        assertEquals(Set.of(5L), active.endOnDelegationRevoked(3, 1, now));
        assertTrue(active.endOnDelegationRevoked(3, 1, now).isEmpty());
        flushAndClear();
        assertTrue(handovers.findActiveForRevocation(3).isEmpty());
        assertFalse(fields.isInActiveHandover(7L));
        assertTrue(fields.findReadableForTask(task.getId(), now).isEmpty());
        assertEquals(1, fields.count());
        handovers.saveAndFlush(new Handover(1, 2, 3L, "DELEGATE", "EMERGENCY", now.plusHours(1)));
        assertEquals(2, handovers.findVisibleTo(1, Set.of()).size());
        assertEquals(1, handovers.findVisibleTo(2, Set.of(3L)).size());
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }
}
