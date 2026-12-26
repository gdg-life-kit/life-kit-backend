package com.lifekit.backend.preview.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/link/participants.sql")
class TaskPreviewIntegrationTest {

    private static final LocalDateTime END = LocalDateTime.of(2027, 1, 24, 15, 0);
    private static final LocalDateTime NOW = END.minusHours(1);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///task_preview");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired TaskPreviewService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired PlatformTransactionManager manager;
    @MockitoBean Clock clock;

    @BeforeEach
    void prepare() {
        when(clock.instant()).thenReturn(NOW.toInstant(ZoneOffset.UTC));
        jdbc.update("UPDATE handovers SET status='ACTIVE', delegation_id=1, initiated_by=12");
        jdbc.update("UPDATE delegations SET status='ACTIVE', owner_id=11, delegate_id=12");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
                VALUES (1, 'task_a', 1, 1, '첫 업무', 'PENDING', ?), (2, 'task_b', 1, 2, '둘째 업무', 'ACCEPTED', ?)
                """, END, END);
        jdbc.update("""
                INSERT INTO task_access_tokens(id, handover_task_id, token_hash, created_at, expires_at) VALUES
                (31, 1, SHA2(UUID(),256), '2027-01-01', ?), (32, 2, SHA2(UUID(),256), '2027-01-01', ?)
                """, END.minusMinutes(10), END);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "ACCEPTED", "IN_PROGRESS", "COMPLETED", "REJECTED"})
    void returnsOnlyPreviewFieldsWithoutChangingTask(String status) {
        jdbc.update("UPDATE handover_tasks SET status=?, updated_at=? WHERE id=1", status, NOW);
        var before = jdbc.queryForMap("SELECT * FROM handover_tasks WHERE id=1");
        var response = service.preview(31);
        assertThat(service.preview(31)).isEqualTo(response);
        assertThat(jdbc.queryForMap("SELECT * FROM handover_tasks WHERE id=1")).isEqualTo(before);
        assertThat(response.toString()).doesNotContain("소유자", "첫 업무", "task_a");

        var body = json.readTree(json.writeValueAsString(response));
        assertThat(body.size()).isEqualTo(5);
        assertThat(body.get("requestId").asString()).isEqualTo("task_a");
        assertThat(body.get("ownerName").asString()).isEqualTo("소유자");
        assertThat(body.get("title").asString()).isEqualTo("첫 업무");
        assertThat(body.get("status").asString()).isEqualTo(status);
        assertThat(body.get("expiresAt").asString()).isEqualTo("2027-01-24T23:50:00+09:00");
    }

    @Test
    void scopesOwnerInitiatedRequestsToOneTaskPerToken() {
        jdbc.update("UPDATE handovers SET delegation_id=NULL, initiated_by=11");
        assertThat(service.preview(31).requestId()).isEqualTo("task_a");
        assertThat(service.preview(32).requestId()).isEqualTo("task_b");
        assertThat(service.preview(32).title()).isEqualTo("둘째 업무");
    }

    @Test
    void rejectsUnknownToken() {
        assertThatThrownBy(() -> service.preview(99)).isInstanceOf(PreviewException.class)
                .hasMessage("INVALID_LINK");
    }

    @ParameterizedTest
    @ValueSource(strings = {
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
        service.preview(31);
        jdbc.update(change);
        assertEnded();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ENDED", "ACCEPTED", "REJECTED", "IN_PROGRESS", "COMPLETED"})
    void readsLatestCommitEvenInsideAnOlderTransaction(String status) {
        // 외부 트랜잭션에 이전 스냅샷이 남아 있어도 종료, 수락·거절 및 진행·완료 커밋을 반영해야 한다.
        try (var writer = Executors.newSingleThreadExecutor()) {
            new TransactionTemplate(manager).executeWithoutResult(tx -> {
                jdbc.queryForList("SELECT status FROM handovers");
                jdbc.queryForList("SELECT status FROM handover_tasks");
                var update = writer.submit(() -> "ENDED".equals(status)
                        ? jdbc.update("UPDATE handovers SET status='ENDED'")
                        : jdbc.update("UPDATE handover_tasks SET status=? WHERE id=1", status));
                assertThat(update).succeedsWithin(10, TimeUnit.SECONDS);
                if ("ENDED".equals(status)) {
                    assertEnded();
                } else {
                    assertThat(service.preview(31).status().name()).isEqualTo(status);
                }
                tx.setRollbackOnly();
            });
        }
    }

    private void assertEnded() {
        assertThatThrownBy(() -> service.preview(31)).isInstanceOf(PreviewException.class)
                .hasMessage("ACCESS_ENDED");
    }
}
