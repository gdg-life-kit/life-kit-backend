package com.lifekit.backend.handover.repository;

import static org.junit.jupiter.api.Assertions.*;

import com.lifekit.backend.handover.entity.Handover;
import com.lifekit.backend.handover.entity.HandoverRecipient;
import com.lifekit.backend.handover.entity.HandoverStatus;
import com.lifekit.backend.handover.entity.HandoverTask;
import com.lifekit.backend.handover.entity.HandoverTaskField;
import com.lifekit.backend.handover.entity.HandoverTaskStatus;
import com.lifekit.backend.handover.entity.ProgressRecordType;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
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
        "CREATE TABLE users (id BIGINT PRIMARY KEY)",
        "CREATE TABLE delegations (id BIGINT PRIMARY KEY)",
        "CREATE TABLE contacts (id BIGINT PRIMARY KEY)",
        "CREATE TABLE task_templates (id BIGINT PRIMARY KEY)",
        "CREATE TABLE life_entries (id BIGINT PRIMARY KEY)"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "file:db/pending/create_handover_tables.sql")
class HandoverRepositoryTest {

    // 선행 마이그레이션 병합 전까지 일회성 MySQL에서 외부 테이블의 참조 키만 제공한다.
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
        jdbc.update("INSERT INTO users VALUES (1), (2)");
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

        assertTrue(handovers.existsByOwnerIdAndStatus(1L, HandoverStatus.ACTIVE));
        assertTrue(handovers.findAllByOwnerIdOrderByStartedAtDescIdDesc(2L).isEmpty());
        assertEquals(1, activeDelegatedCount());
        handovers.findByPublicId(handover.getPublicId()).orElseThrow().end(2, now.plusHours(1));
        flushAndClear();

        assertEquals(0, activeDelegatedCount());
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
        handovers.findByPublicId(handover.getPublicId()).orElseThrow().end(1, now);
        flushAndClear();

        task.accept(now);
        assertThrows(OptimisticLockingFailureException.class, () -> tasks.saveAndFlush(task));
    }

    @Test
    void deletingSourceKeepsSnapshot() {
        UUID uid = UUID.randomUUID();
        fields.saveAndFlush(new HandoverTaskField(task, 7L, uid, "label-cipher", "value-cipher"));
        jdbc.update("DELETE FROM life_entries WHERE id = 7");
        em.clear();

        var snapshot = fields.findAllByHandoverTaskIdOrderByIdAsc(task.getId()).getFirst();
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

    private int activeDelegatedCount() {
        return handovers.findAllByDelegationIdAndInitiatedByAndStatusOrderByStartedAtDescIdDesc(
                3L, 2L, HandoverStatus.ACTIVE).size();
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }
}
