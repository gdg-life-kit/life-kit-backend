package com.lifekit.backend.decision.service;

import static com.lifekit.backend.decision.dto.Decision.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.decision.dto.Decision;
import com.lifekit.backend.decision.dto.DecisionRequest;
import com.lifekit.backend.decision.dto.DecisionResponse;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {"/link/participants.sql", "/decision/references.sql"})
class TaskDecisionIntegrationTest {

    private static final LocalDateTime END = LocalDateTime.of(2027, 1, 24, 15, 0);
    private static final LocalDateTime NOW = END.minusHours(1);

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///task_decision");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired TaskDecisionService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired PlatformTransactionManager manager;
    @MockitoBean Clock clock;
    @MockitoBean TaskRejectionNotifier notifier;

    @BeforeEach
    void prepare() {
        at(NOW);
        jdbc.update("DELETE FROM test_rejections");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("UPDATE delegations SET status = 'ACTIVE', owner_id = 11, delegate_id = 12");
        jdbc.update("UPDATE handovers SET status = 'ACTIVE', initiated_by = 12, delegation_id = 1");
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
                VALUES (3, 'rq_a', 1, 1, 'first', 'PENDING', ?), (4, 'rq_b', 1, 2, 'second', 'PENDING', ?)
                """, END, END);
        jdbc.update("""
                INSERT INTO task_access_tokens(id, handover_task_id, token_hash, created_at, expires_at)
                VALUES (7, 3, SHA2(UUID(),256), '2026-01-01', ?),
                       (8, 4, SHA2(UUID(),256), '2026-01-01', ?)
                """, END.plusDays(1), END);
        doAnswer(call -> {
            jdbc.update("INSERT INTO test_rejections VALUES (?)", call.<Long>getArgument(0));
            return null;
        }).when(notifier).notifyOwner(anyLong());
    }

    private void at(LocalDateTime utc) {
        when(clock.instant()).thenReturn(utc.toInstant(ZoneOffset.UTC));
    }

    private DecisionResponse decide(long tokenId, Decision choice) {
        return service.decide(tokenId, new DecisionRequest(choice));
    }

    private long version() {
        return jdbc.queryForObject("SELECT version FROM handover_tasks WHERE id = 3", Long.class);
    }

    private List<Long> notifications() {
        return jdbc.queryForList("SELECT task_id FROM test_rejections", Long.class);
    }

    @Test
    void twoTasksRemainIndependentAndExposeOnlyAnswerFields() {
        var first = decide(7, ACCEPT);
        var second = decide(8, REJECT);
        assertThat(json.<JsonNode>valueToTree(first)).isEqualTo(json.readTree("""
                {"requestId":"rq_a","status":"ACCEPTED"}
                """));
        assertThat(json.<JsonNode>valueToTree(second)).isEqualTo(json.readTree("""
                {"requestId":"rq_b","status":"REJECTED"}
                """));
        at(NOW.plusMinutes(10));
        assertThat(decide(7, ACCEPT)).isEqualTo(first);
        assertThat(decide(8, REJECT)).isEqualTo(second);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM handover_tasks WHERE version = 1 AND rejection_reason IS NULL
                AND ((id = 3 AND accepted_at = ? AND rejected_at IS NULL)
                  OR (id = 4 AND rejected_at = ? AND accepted_at IS NULL))
                """, Long.class, NOW, NOW)).isEqualTo(2);
        assertThat(notifications()).containsExactly(4L);
    }

    @Test
    void deadlineOverridesEvenAnIdenticalOrOppositeReplay() {
        at(END.minusNanos(1000));
        decide(7, REJECT);
        at(END);
        assertThatThrownBy(() -> decide(7, REJECT)).hasMessage("ACCESS_ENDED");
        at(END.plusNanos(1000));
        assertThatThrownBy(() -> decide(7, ACCEPT)).hasMessage("ACCESS_ENDED");
        assertThat(version()).isOne();
        assertThat(notifications()).containsExactly(3L);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE handovers SET status = 'ENDED'",
            "UPDATE handovers SET delegation_id = NULL",
            "UPDATE delegations SET status = 'REVOKED'",
            "UPDATE delegations SET delegate_id = 99",
            "UPDATE delegations SET owner_id = 99",
            "UPDATE task_access_tokens SET revoked_at = UTC_TIMESTAMP(6)",
            "UPDATE task_access_tokens SET expires_at = '2027-01-24 14:00:00'",
            "UPDATE handover_tasks SET access_revoked_at = UTC_TIMESTAMP(6)"
    })
    void noMutationWhenAccessEnds(String change) {
        jdbc.update(change);
        assertThatThrownBy(() -> decide(7, REJECT)).isInstanceOf(DecisionException.class).hasMessage("ACCESS_ENDED");
        assertThat(version()).isZero();
        assertThat(notifications()).isEmpty();
    }

    @Test
    void ownerInitiatedHandoverAndCompletedReplayKeepProgress() {
        jdbc.update("UPDATE handovers SET initiated_by = owner_id, delegation_id = NULL");
        var answer = decide(7, ACCEPT);
        jdbc.update("UPDATE handover_tasks SET status = 'COMPLETED' WHERE id = 3");
        assertThat(decide(7, ACCEPT)).isEqualTo(answer);
        assertThat(jdbc.queryForObject("SELECT status FROM handover_tasks WHERE id = 3", String.class))
                .isEqualTo("COMPLETED");
        assertThat(version()).isOne();
    }

    @Test
    void notificationFailureRollsBackBothWrites() {
        doAnswer(call -> {
            jdbc.update("INSERT INTO test_rejections VALUES (3)");
            throw new IllegalStateException("알림 저장 실패");
        }).when(notifier).notifyOwner(3);
        assertThatThrownBy(() -> decide(7, REJECT)).isInstanceOf(IllegalStateException.class);
        assertThat(version()).isZero();
        assertThat(notifications()).isEmpty();
        assertThat(decide(7, ACCEPT).status()).isEqualTo(DecisionResponse.Status.ACCEPTED);
    }

    @ParameterizedTest
    @CsvSource({"ACCEPT,ACCEPT", "REJECT,REJECT", "ACCEPT,REJECT"})
    void concurrentDecisionsCommitOnce(Decision first, Decision second) throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.function.Function<Decision, String> attempt = choice -> {
                ready.countDown();
                try {
                    start.await();
                    return decide(7, choice).status().name();
                } catch (DecisionException failure) {
                    return failure.getCode().name();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            };
            var a = pool.submit(() -> attempt.apply(first));
            var b = pool.submit(() -> attempt.apply(second));
            boolean bothReady = ready.await(10, TimeUnit.SECONDS);
            start.countDown();
            assertThat(bothReady).isTrue();
            var results = List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS));
            var saved = jdbc.queryForObject("SELECT status FROM handover_tasks WHERE id = 3", String.class);
            assertThat(saved).isIn("ACCEPTED", "REJECTED");
            assertThat(results).containsExactlyInAnyOrder(saved, first == second ? saved : "REQUEST_DECIDED");
            assertThat(version()).isOne();
            assertThat(notifications()).hasSize("REJECTED".equals(saved) ? 1 : 0);
        }
    }

    @Test
    void concurrentClosureBlocksDecision() throws Exception {
        var started = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var job = new TransactionTemplate(manager).execute(tx -> {
                jdbc.update("UPDATE handovers SET status = 'ENDED' WHERE id = 1");
                var pending = pool.submit(() -> {
                    started.countDown();
                    assertThatThrownBy(() -> decide(7, REJECT)).hasMessage("ACCESS_ENDED");
                });
                try {
                    assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                return pending;
            });
            job.get(15, TimeUnit.SECONDS);
        }
        assertThat(version()).isZero();
        assertThat(notifications()).isEmpty();
    }
}
