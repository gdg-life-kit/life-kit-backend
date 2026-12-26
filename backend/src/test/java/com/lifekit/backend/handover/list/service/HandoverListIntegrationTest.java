package com.lifekit.backend.handover.list.service;

import static com.lifekit.backend.handover.list.dto.HandoverListResponse.Role.*;
import static org.assertj.core.api.Assertions.*;

import com.lifekit.backend.handover.list.dto.HandoverListResponse.Status;
import com.lifekit.backend.handover.list.dto.HandoverListResponse.Summary;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@org.springframework.test.annotation.DirtiesContext
@SpringBootTest
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/handover-list/participants.sql")
class HandoverListIntegrationTest {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///handover_list");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired HandoverListService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired PlatformTransactionManager manager;

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM handovers");
        jdbc.update("DELETE FROM delegations");
        jdbc.update("""
                INSERT INTO delegations (id, owner_id, delegate_id, status, public_id, delegate_name, created_at, updated_at) VALUES
                (10, 1, 4, 'ACTIVE', 'dl_10', '대리인', NOW(), NOW()), (20, 2, 1, 'ACTIVE', 'dl_20', '대리인', NOW(), NOW()), (30, 3, 1, 'ACTIVE', 'dl_30', '대리인', NOW(), NOW()), (40, 4, 1, 'ACTIVE', 'dl_40', '대리인', NOW(), NOW())
                """);
        jdbc.update("""
                INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, status, started_at, handover_type, situation) VALUES
                (1, 'ho_old', 1, 1, NULL, 'ENDED', '2027-01-01 15:00:00', 'SELF', 'EMERGENCY'),
                (2, 'ho_owner', 1, 4, 10, 'ACTIVE', '2027-01-04 15:00:00', 'DELEGATE', 'EMERGENCY'),
                (3, 'ho_b', 2, 1, 20, 'ACTIVE', '2027-01-03 15:00:00', 'DELEGATE', 'EMERGENCY'),
                (4, 'ho_c', 3, 1, 30, 'ACTIVE', '2027-01-03 15:00:00', 'DELEGATE', 'EMERGENCY'),
                (5, 'ho_ended', 2, 1, 20, 'ENDED', '2027-01-02 15:00:00', 'DELEGATE', 'EMERGENCY'),
                (6, 'ho_direct', 4, 4, NULL, 'ACTIVE', '2027-01-05 15:00:00', 'SELF', 'EMERGENCY')
                """);
    }

    @Test
    void mergesBothRolesInStableOrderAndDoesNotChangeHistory() {
        var before = jdbc.queryForList("SELECT * FROM handovers ORDER BY id");
        var list = service.list(1);
        assertThat(list.items()).extracting(Summary::handoverId)
                .containsExactly("ho_owner", "ho_c", "ho_b", "ho_old");
        assertThat(list.items()).extracting(Summary::myRole).containsExactly(OWNER, DELEGATE, DELEGATE, OWNER);
        assertThat(list.items()).extracting(Summary::ownerName)
                .containsExactly("소유자A", "소유자C", "소유자B", "소유자A");
        assertThat(service.list(1)).isEqualTo(list);
        assertThat(jdbc.queryForList("SELECT * FROM handovers ORDER BY id")).isEqualTo(before);
    }

    @Test
    void keepsOwnerHistoryAndOrdersByTimeInsteadOfStatus() {
        jdbc.update("UPDATE handovers SET started_at='2026-12-31 15:00:00' WHERE id=3");
        var items = service.list(2).items();
        assertThat(items).extracting(Summary::handoverId).containsExactly("ho_ended", "ho_b");
        assertThat(items).extracting(Summary::status).containsExactly(Status.ENDED, Status.ACTIVE);
        assertThat(items).extracting(Summary::myRole).containsOnly(OWNER);
    }

    @Test
    void serializesOnlySummaryFieldsAndUsesKoreanTime() {
        var body = json.readTree(json.writeValueAsString(service.list(1)));
        assertThat(body.size()).isOne();
        var item = body.get("items").get(1);
        assertThat(item.size()).isEqualTo(5);
        assertThat(item.get("handoverId").asString()).isEqualTo("ho_c");
        assertThat(item.get("ownerName").asString()).isEqualTo("소유자C");
        assertThat(item.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(item.get("startedAt").asString()).isEqualTo("2027-01-04T00:00:00+09:00");
        assertThat(item.get("myRole").asString()).isEqualTo("DELEGATE");
    }

    @Test
    void unrelatedMemberGetsEmptyArray() {
        assertThat(json.writeValueAsString(service.list(5))).isEqualTo("{\"items\":[]}");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE delegations SET status='PENDING' WHERE id=20",
            "UPDATE delegations SET status='REVOKED' WHERE id=20",
            "UPDATE delegations SET owner_id=5 WHERE id=20",
            "UPDATE delegations SET delegate_id=4 WHERE id=20",
            "UPDATE handovers SET initiated_by=4 WHERE id=3",
            "UPDATE handovers SET delegation_id=NULL WHERE id=3",
            "UPDATE handovers SET status='ENDED' WHERE id=3"
    })
    void checksOwnerInitiatorAndConnectionOnEachRead(String change) {
        assertThat(service.list(1).items()).extracting(Summary::handoverId).contains("ho_b");
        jdbc.update(change);
        assertThat(service.list(1).items()).extracting(Summary::handoverId)
                .containsExactly("ho_owner", "ho_c", "ho_old");
        assertThat(service.list(2).items()).extracting(Summary::handoverId).containsExactly("ho_b", "ho_ended");
    }

    @Test
    void reconnectingSameMembersDoesNotRestoreOldAccess() {
        jdbc.update("UPDATE delegations SET status='REVOKED' WHERE id=20");
        jdbc.update("INSERT INTO delegations (id, owner_id, delegate_id, status, public_id, delegate_name, created_at, updated_at) VALUES (21, 2, 1, 'ACTIVE', 'dl_21', '대리인', NOW(), NOW())");
        assertThat(service.list(1).items()).extracting(Summary::handoverId).doesNotContain("ho_b", "ho_ended");
    }

    @Test
    void rejectsSelfDelegationAndKeepsOwnerRole() {
        // V6에서 본인과 대리인이 같은 연결은 생성할 수 없다.
        assertThatThrownBy(() -> jdbc.update("UPDATE delegations SET delegate_id=1 WHERE id=10"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class)
                .hasMessageContaining("chk_delegations_distinct_users");
        jdbc.update("UPDATE handovers SET initiated_by=1 WHERE id=2");
        var items = service.list(1).items();
        assertThat(items).hasSize(4);
        assertThat(items.getFirst().myRole()).isEqualTo(OWNER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE handovers SET status='ENDED' WHERE id=3",
            "UPDATE delegations SET status='REVOKED' WHERE id=20"})
    void seesChangesCommittedByAnotherConnection(String change) {
        try (var writer = Executors.newSingleThreadExecutor()) {
            var transaction = new TransactionTemplate(manager);
            transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            transaction.setReadOnly(true);
            transaction.executeWithoutResult(tx -> {
                assertThat(service.list(1).items()).extracting(Summary::handoverId).contains("ho_b");
                var update = writer.submit(() -> jdbc.update(change));
                assertThat(update).succeedsWithin(10, TimeUnit.SECONDS);
                assertThat(service.list(1).items()).extracting(Summary::handoverId).doesNotContain("ho_b");
            });
        }
    }

    @Test
    void queriesMultipleOwnersWithOneSelect() {
        // 같은 MySQL 연결에서 SELECT 실행 횟수를 측정해 소유자별 추가 조회를 감지한다.
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            long before = selects();
            assertThat(service.list(1).items()).hasSize(4);
            assertThat(selects() - before).isOne();
        });
    }

    private long selects() {
        return jdbc.queryForObject("SHOW SESSION STATUS LIKE 'Com_select'", (rs, row) -> rs.getLong(2));
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE handovers SET started_at=NULL WHERE id=2",
            "UPDATE users SET name=REPEAT('x', 31) WHERE id=1"})
    void rejectsInvalidPersistedData(String change) {
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            jdbc.update(change);
            assertThatThrownBy(() -> service.list(1)).isInstanceOf(HandoverListException.class)
                    .hasMessage("INTERNAL_ERROR").hasNoCause();
            tx.setRollbackOnly();
        });
    }
}
