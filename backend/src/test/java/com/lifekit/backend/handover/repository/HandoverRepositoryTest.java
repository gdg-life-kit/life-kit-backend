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
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Transactional
class HandoverRepositoryTest {

    private static final boolean REAL_SCHEMA = Boolean.getBoolean("handover.realSchema");

    @BeforeAll
    static void prepareReferences(@Autowired JdbcTemplate jdbc) {
        if (REAL_SCHEMA) {
            var expected = new java.util.ArrayList<>(List.of("1", "2", "3", "4", "5", "6", "7", "8", "1000"));
            if (Boolean.getBoolean("handover.fullSchema")) {
                expected.addAll(List.of("1001", "1002", "1003", "1004", "1005", "1006"));
            }
            assertEquals(expected, jdbc.queryForList(
                    "SELECT version FROM flyway_schema_history WHERE success = 1 ORDER BY installed_rank", String.class));
            return;
        }
        // 선행 PR 없이 실행하는 단독 테스트에서만 최소 참조 테이블을 사용한다.
        for (String table : List.of("delegations", "contacts", "task_templates", "life_entries")) {
            jdbc.execute("CREATE TABLE " + table + " (id BIGINT PRIMARY KEY)");
        }
        new ResourceDatabasePopulator(new FileSystemResource("db/pending/create_handover_tables.sql"))
                .execute(jdbc.getDataSource());
    }

    // 외부 테이블을 포함한 검증은 개발 DB와 격리된 일회성 MySQL에서 수행한다.
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        // 이 격리 테스트는 V3 이후의 참조 테이블을 전용 SQL로 구성한다.
        properties.add("spring.flyway.target", () -> "3");
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///handover");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
        properties.add("spring.datasource.username", () -> "test");
        properties.add("spring.datasource.password", () -> "test");
        properties.add("spring.flyway.enabled", () -> "true");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> REAL_SCHEMA ? "validate" : "none");
    }

    @Autowired HandoverRepository handovers;
    @Autowired HandoverRecipientRepository recipients;
    @Autowired HandoverTaskRepository tasks;
    @Autowired HandoverTaskFieldRepository fields;
    @Autowired TaskProgressLogRepository logs;
    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    private final LocalDateTime now = LocalDateTime.of(2026, 12, 18, 1, 0);
    private Handover handover;
    private HandoverRecipient recipient;
    private HandoverTask task;

    @BeforeEach
    void setUp() {
        jdbc.update("""
                INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
                VALUES (1, 'u_owner', '소유자', 'dummy-owner', 'GENERAL', NOW(), NOW()),
                       (2, 'u_delegate', '대리인', 'dummy-delegate', 'DELEGATE_ONLY', NOW(), NOW()),
                       (8, 'u_other', '다른 회원', 'dummy-other', 'GENERAL', NOW(), NOW())
                """);
        if (REAL_SCHEMA) {
            new ResourceDatabasePopulator(new ClassPathResource("handover/references.sql"))
                    .execute(jdbc.getDataSource());
        } else {
            jdbc.update("INSERT INTO delegations VALUES (3), (9)");
            jdbc.update("INSERT INTO contacts VALUES (4), (10)");
            jdbc.update("INSERT INTO task_templates VALUES (5), (6)");
            jdbc.update("INSERT INTO life_entries VALUES (7)");
        }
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
        if (REAL_SCHEMA) {
            // V8의 공개 설정은 원본 삭제를 제한한다. 설정을 해제한 뒤에도 인계 사본은 남아야 한다.
            assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("DELETE FROM life_entries WHERE id = 7"));
            assertEquals(1, jdbc.update("DELETE FROM task_share_fields WHERE life_entry_id = 7"));
        }
        assertEquals(1, jdbc.update("DELETE FROM life_entries WHERE id = 7"));
        em.clear();

        var snapshot = fields.findReadableForTask(task.getId(), now).getFirst();
        assertNull(snapshot.getLifeEntryId());
        assertEquals(uid.toString(), snapshot.getSnapshotUid());
        assertEquals("label-cipher", snapshot.getLabelCiphertext());
        assertEquals("value-cipher", snapshot.getValueCiphertext());
    }

    @Test
    void duplicateAssignmentIsRejectedAfterReload() {
        flushAndClear();
        var active = handovers.findByPublicId(handover.getPublicId()).orElseThrow();
        var other = recipients.save(active.addRecipient(10, "다른 담당자", "dummy-other", now));
        assertThrows(IllegalArgumentException.class, () -> other.assign(5, "중복", null, now.plusDays(1), now));
        assertEquals(1, tasks.count());
    }

    @Test
    void sameTemplateCannotBeAssignedTwiceToOneRecipient() {
        assertThrows(IllegalArgumentException.class, () -> recipient.assign(5, "중복", null, now.plusDays(1), now));
        // 도메인 검증을 우회하는 직접 삽입도 기존 유니크 키가 막는지 확인한다.
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO handover_tasks (public_id, handover_recipient_id, task_template_id,
                    title, share_until, created_at, updated_at)
                VALUES ('duplicate', ?, 5, '중복', ?, ?, ?)
                """, recipient.getId(), now.plusDays(1), now, now));
    }

    @Test
    void missingSourceReferencesAreRejected() {
        fields.saveAndFlush(new HandoverTaskField(task, 7L, UUID.randomUUID(), "label", "value"));
        assertThrows(DataIntegrityViolationException.class, () ->
                jdbc.update("UPDATE handovers SET delegation_id = 99 WHERE id = ?", handover.getId()));
        assertThrows(DataIntegrityViolationException.class, () ->
                jdbc.update("UPDATE handover_recipients SET contact_id = 99 WHERE id = ?", recipient.getId()));
        assertThrows(DataIntegrityViolationException.class, () ->
                jdbc.update("UPDATE handover_tasks SET task_template_id = 99 WHERE id = ?", task.getId()));
        assertThrows(DataIntegrityViolationException.class, () ->
                jdbc.update("UPDATE handover_task_fields SET life_entry_id = 99 WHERE handover_task_id = ?", task.getId()));
    }

    @Test
    void allMemberReferencesMustExist() {
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("UPDATE handovers SET owner_id = 99 WHERE id = ?", handover.getId()));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("UPDATE handovers SET initiated_by = 99 WHERE id = ?", handover.getId()));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("UPDATE handovers SET ended_by = 99 WHERE id = ?", handover.getId()));
    }

    @Test
    void ownerCanAlsoInitiateAnotherMembersHandover() {
        var other = handovers.save(new Handover(8, 1, 9L, "DELEGATE", "EMERGENCY", now.plusMinutes(1)));
        assertEquals(List.of(other, handover), handovers.findVisibleTo(1, Set.of(9L)));
        assertFalse(other.canView(2, 9L));
        assertThrows(IllegalArgumentException.class, () -> other.end(2, 9L, now.plusMinutes(2)));
        other.end(8, null, now.plusMinutes(2));
        assertEquals(List.of(handover), handovers.findVisibleTo(1, Set.of(9L)));
    }

    @Test
    void snapshotClosesAtTheExactDatabaseDeadline() {
        task.accept(now);
        fields.save(new HandoverTaskField(task, 7L, UUID.randomUUID(), "label", "value"));
        flushAndClear();
        var deadline = task.getShareUntil();
        // MySQL DATETIME(6)의 최소 단위는 1마이크로초다.
        assertEquals(1, fields.findReadableForTask(task.getId(), deadline.minusNanos(1000)).size());
        assertTrue(fields.findReadableForTask(task.getId(), deadline).isEmpty());
        assertTrue(fields.findReadableForTask(task.getId(), deadline.plusNanos(1000)).isEmpty());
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

    // 별도 트랜잭션이 초기 데이터를 볼 수 있도록 아래 테스트만 자동 롤백을 사용하지 않는다.
    @AfterEach
    void cleanCommittedFixtures() {
        if (TestTransaction.isActive()) {
            return;
        }
        if (REAL_SCHEMA) {
            jdbc.update("DELETE FROM delegation_permissions");
            jdbc.update("DELETE FROM task_share_fields");
            jdbc.update("DELETE FROM task_share_settings");
        }
        for (String table : List.of("task_progress_logs", "handover_task_fields", "handover_tasks",
                "handover_recipients", "handovers", "life_entries", "task_templates",
                "contacts", "delegations", "users")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void duplicateAssignmentRollsBackEntireNewHandover() {
        var tx = new TransactionTemplate(transactionManager);
        assertThrows(IllegalArgumentException.class, () -> tx.executeWithoutResult(status -> {
            var next = handovers.save(new Handover(8, 1, 9L, "DELEGATE", "EMERGENCY", now));
            var first = recipients.save(next.addRecipient(4, "첫 담당자", "dummy", now));
            tasks.save(first.assign(6, "업무", null, now.plusDays(1), now));
            var second = recipients.save(next.addRecipient(10, "다른 담당자", "dummy-other", now));
            second.assign(6, "중복", null, now.plusDays(1), now);
        }));
        assertTrue(handovers.findVisibleTo(8, Set.of()).isEmpty());
        assertEquals(1, recipients.count());
        assertEquals(1, tasks.count());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentStartsOnlyCreateOneActiveHandover() throws Exception {
        Runnable start = () -> handovers.saveAndFlush(new Handover(8, 1, 9L, "DELEGATE", "EMERGENCY", now));
        race(start, start, DataIntegrityViolationException.class);
        assertEquals(1, handovers.findVisibleTo(8, Set.of()).size());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(ProgressRecordType.class)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void recordStartedBeforeClosureCannotCommitAfterRevocation(ProgressRecordType type) {
        var writer = new TransactionTemplate(transactionManager);
        var closer = new TransactionTemplate(transactionManager);
        closer.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
        writer.executeWithoutResult(status -> tasks.findByPublicId(task.getPublicId()).orElseThrow().accept(now));

        // 작성 요청이 업무를 읽은 뒤 종료 요청이 먼저 커밋되는 순서를 고정한다.
        assertThrows(OptimisticLockingFailureException.class, () -> writer.executeWithoutResult(status -> {
            var stale = tasks.findById(task.getId()).orElseThrow();
            assertTrue(stale.isAccessOpen(now));
            closer.executeWithoutResult(inner -> handovers.findByPublicId(handover.getPublicId())
                    .orElseThrow().end(1, null, now.plusSeconds(1)));
            logs.saveAndFlush(stale.record(type, type == ProgressRecordType.NOTE ? "진행" : null, now));
        }));
        assertEquals(0, logs.count());
        assertEquals(HandoverTaskStatus.REVOKED, tasks.findById(task.getId()).orElseThrow().getStatus());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void conflictingDecisionsAreSerialized() throws Exception {
        String id = task.getPublicId();
        race(() -> tasks.findByPublicId(id).orElseThrow().accept(now),
                () -> tasks.findByPublicId(id).orElseThrow().reject("거절", now), IllegalStateException.class);
        var saved = tasks.findById(task.getId()).orElseThrow();
        assertTrue(Set.of(HandoverTaskStatus.ACCEPTED, HandoverTaskStatus.REJECTED).contains(saved.getStatus()));
        assertNotEquals(saved.getAcceptedAt() == null, saved.getRejectedAt() == null);
    }

    private void race(Runnable first, Runnable second, Class<? extends RuntimeException> expected) throws Exception {
        var barrier = new CyclicBarrier(2);
        var tx = new TransactionTemplate(transactionManager);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = List.of(first, second).stream().map(action -> pool.submit(() -> {
                try {
                    tx.executeWithoutResult(status -> {
                        try {
                            barrier.await(10, TimeUnit.SECONDS);
                        } catch (Exception e) {
                            throw new AssertionError(e);
                        }
                        action.run();
                    });
                    return true;
                } catch (RuntimeException e) {
                    if (!expected.isInstance(e)) {
                        throw e;
                    }
                    return false;
                }
            })).toList();
            assertNotEquals(results.getFirst().get(20, TimeUnit.SECONDS), results.getLast().get(20, TimeUnit.SECONDS));
        }
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }
}
