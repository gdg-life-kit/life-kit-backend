package com.lifekit.backend.handover.end.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.handover.end.dto.HandoverEndResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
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
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import tools.jackson.databind.json.JsonMapper;

@org.springframework.test.annotation.DirtiesContext
@SpringBootTest
@Import(EndTestConfig.class)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/handover-end/participants.sql")
@Sql("/handover-end/data.sql")
class HandoverEndIntegrationTest {

    private static final Instant NOW = Instant.parse("2027-01-01T15:00:00.123456789Z");
    private final String key = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///handover_end");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired HandoverEndService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @MockitoBean Clock clock;

    @BeforeEach
    void setClock() {
        when(clock.instant()).thenReturn(NOW);
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2})
    void closesOnlyTargetAndKeepsHistory(long actor) {
        var response = service.end(actor, "ho_A", key);
        assertThat(json.readTree(json.writeValueAsString(response))).isEqualTo(json.readTree("""
                {"handoverId":"ho_A","status":"ENDED","endedAt":"2027-01-02T00:00:00.123456+09:00",
                 "clearedTaskIds":["tk_a","tk_b","tk_done","tk_expired"]}
                """));
        assertThat(jdbc.queryForObject("SELECT ended_by FROM handovers WHERE id=1", Long.class)).isEqualTo(actor);
        assertThat(jdbc.queryForList("SELECT status FROM handover_tasks ORDER BY id", String.class))
                .containsExactly("REVOKED", "REVOKED", "REVOKED", "COMPLETED", "REJECTED", "EXPIRED", "REVOKED", "PENDING");
        assertThat(count("handover_tasks WHERE access_revoked_at='2026-12-27'")).isEqualTo(2);
        assertThat(count("handover_tasks WHERE completed_at IS NOT NULL OR rejected_at IS NOT NULL")).isEqualTo(2);
        assertThat(count("handover_tasks WHERE share_until='2027-01-03'")).isEqualTo(7);
        assertThat(count("test_links WHERE revoked_at IS NULL AND task_id=8")).isOne();
        assertThat(count("test_links WHERE revoked_at='2026-12-27'")).isEqualTo(2);
        assertThat(count("test_links WHERE revoked_at='2027-01-01 15:00:00.123456'")).isEqualTo(5);
        assertThat(count("test_sms WHERE stopped_at IS NOT NULL")).isEqualTo(2);
        assertThat(count("task_share_settings WHERE share_until IS NULL AND expiry_notified_at IS NULL")).isEqualTo(4);
        assertThat(count("task_share_settings WHERE task_template_id=13 AND share_until='2027-01-07'")).isOne();
        assertThat(count("task_share_settings WHERE task_template_id IN (17,18,19) AND updated_at = '2026-12-29'")).isEqualTo(3);
        jdbc.update("INSERT INTO handovers (id, public_id, owner_id, initiated_by, status, handover_type, situation) VALUES (3,'ho_new',1,1,'ACTIVE','SELF','EMERGENCY')");
    }

    @Test
    void directOwnerCanEndWithNoSettingsToClear() {
        jdbc.update("UPDATE task_share_settings SET share_until=NULL");
        var first = service.end(3, "ho_B", key);
        assertThat(first.clearedTaskIds()).isEmpty();
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        assertThat(service.end(3, "ho_B", key)).isEqualTo(first);
        assertThat(count("handovers WHERE id=1 AND status='ACTIVE'")).isOne();
    }

    @Test
    void completedTasksRemainCompletedAndDuplicateTemplatesAreClearedOnce() {
        jdbc.update("UPDATE handover_tasks SET status='COMPLETED' WHERE id<8");
        jdbc.update("UPDATE handover_tasks SET task_template_id=11 WHERE id=4");
        assertThat(service.end(1, "ho_A", key).clearedTaskIds()).containsExactly("tk_a","tk_b","tk_expired");
        assertThat(count("handover_tasks WHERE status='COMPLETED'")).isEqualTo(7);
    }

    @ParameterizedTest
    @CsvSource({"-1,REVOKED", "0,EXPIRED", "1,EXPIRED"})
    void usesExclusiveDeadline(int micros, String expected) {
        var deadline = LocalDateTime.of(2027, 1, 3, 0, 0).toInstant(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(deadline.plusNanos(micros * 1000L));
        service.end(1, "ho_A", key);
        assertThat(jdbc.queryForObject("SELECT status FROM handover_tasks WHERE id=1", String.class)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE delegations SET status='REVOKED'",
            "UPDATE delegations SET status='PENDING'",
            "UPDATE delegations SET owner_id=4",
            "UPDATE delegations SET delegate_id=4",
            "UPDATE handovers SET initiated_by=4 WHERE id=1",
            "UPDATE handovers SET initiated_by=1, delegation_id=NULL WHERE id=1"
    })
    void delegateCannotEndWithoutOriginalActiveConnection(String change) {
        jdbc.update(change);
        assertThatThrownBy(() -> service.end(2, "ho_A", key)).hasMessage("FORBIDDEN");
        assertThat(count("test_keys")).isZero();
        assertThat(service.end(1, "ho_A", key).clearedTaskIds()).isNotEmpty();
    }

    @Test
    void reconnectionDoesNotAuthorizeOldHandover() {
        jdbc.update("UPDATE delegations SET status='REVOKED'");
        jdbc.update("INSERT INTO delegations (id, owner_id, delegate_id, status, public_id, delegate_name, created_at, updated_at) VALUES (6, 1, 2, 'ACTIVE', 'dl_6', '대리인', NOW(), NOW())");
        assertThatThrownBy(() -> service.end(2, "ho_A", key)).hasMessage("FORBIDDEN");
        assertThatThrownBy(() -> service.end(4, "ho_A", key)).hasMessage("FORBIDDEN");
        assertThatThrownBy(() -> service.end(1, "ho_a", key)).hasMessage("NOT_FOUND");
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2})
    void repeatedRetriesConfirmOriginalEndWithoutRepeatingSideEffects(long actor) {
        var first = service.end(actor, "ho_A", key);
        assertThat(first.clearedTaskIds()).containsExactly("tk_a", "tk_b", "tk_done", "tk_expired");
        var confirmation = new HandoverEndResponse(first.handoverId(), first.status(), first.endedAt(), List.of());

        // 응답 유실 뒤 같은 기한을 다시 설정해도 재시도는 새 설정이나 기존 중단 시각을 바꾸지 않는다.
        jdbc.update("UPDATE task_share_settings SET share_until='2027-01-03' WHERE task_template_id=11");
        for (int retry = 1; retry <= 2; retry++) {
            when(clock.instant()).thenReturn(NOW.plusSeconds(60L * retry));
            assertThat(service.end(actor, "ho_A", key)).isEqualTo(confirmation);
        }
        assertThat(count("task_share_settings WHERE task_template_id=11 AND share_until='2027-01-03'")).isOne();
        assertThat(count("test_sms WHERE stopped_at='2027-01-01 15:00:00.123456'")).isEqualTo(2);
        assertThat(count("test_links WHERE revoked_at='2027-01-01 15:00:00.123456'")).isEqualTo(5);
        assertThat(count("handover_tasks WHERE version=1")).isEqualTo(5);
        assertThat(count("test_keys")).isOne();
    }

    @Test
    void confirmsOriginalEndAfterDisconnectWithoutClearingNewSettings() {
        var original = service.end(2, "ho_A", key);
        jdbc.update("UPDATE delegations SET status='REVOKED'");
        jdbc.update("UPDATE task_share_settings SET share_until='2027-01-03' WHERE task_template_id=11");
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        var replay = service.end(2, "ho_A", key);
        assertThat(replay).isEqualTo(new HandoverEndResponse(
                original.handoverId(), original.status(), original.endedAt(), List.of()));
        assertThat(count("task_share_settings WHERE task_template_id=11 AND share_until IS NOT NULL")).isOne();
        assertThatThrownBy(() -> service.end(2, "ho_A", UUID.randomUUID().toString())).hasMessage("FORBIDDEN");
        assertThatThrownBy(() -> service.end(1, "ho_A", key)).hasMessage("HANDOVER_ENDED");
        assertThat(count("test_keys")).isOne();
    }

    @ParameterizedTest
    @CsvSource({
            "handover_tasks, version = 0",
            "test_links, task_id <> 1 OR revoked_at IS NULL",
            "test_sms, stopped_at IS NULL",
            "task_share_settings, updated_at = '2026-12-29'",
            "test_keys, result_id IS NULL"
    })
    void rollsBackFailuresAndAllowsRetry(String table, String constraint) {
        // V8의 updated_at은 필수 값이므로 초기 시각과 비교해 롤백 여부를 판별한다.
        // 테스트 테이블에만 제약을 추가해 각 단계의 실제 쓰기 실패와 앞선 변경의 롤백을 검증한다.
        jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT fail_step CHECK (" + constraint + ")");
        try {
            assertThatThrownBy(() -> service.end(1, "ho_A", key)).isInstanceOf(HandoverEndException.class)
                    .hasMessage("INTERNAL_ERROR").hasNoCause();
        } finally {
            jdbc.execute("ALTER TABLE " + table + " DROP CHECK fail_step");
        }
        assertThat(count("handovers WHERE status='ACTIVE' AND ended_by IS NULL AND ended_at IS NULL")).isEqualTo(2);
        assertThat(count("handover_tasks WHERE version<>0")).isZero();
        assertThat(count("test_links WHERE revoked_at IS NOT NULL")).isEqualTo(2);
        assertThat(count("test_sms WHERE stopped_at IS NOT NULL")).isZero();
        assertThat(count("task_share_settings WHERE updated_at <> '2026-12-29'")).isZero();
        assertThat(count("test_keys")).isZero();
        assertThat(service.end(1, "ho_A", key).clearedTaskIds()).hasSize(4);
    }

    @ParameterizedTest
    @CsvSource({"1,true", "1,false", "2,false"})
    void onlyOneConcurrentRequestChangesState(long other, boolean sameKey) throws Exception {
        var ready = new CountDownLatch(2);
        String next = sameKey ? key : UUID.randomUUID().toString();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> attempt(1, key, ready));
            var second = pool.submit(() -> attempt(other, next, ready));
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("changed", sameKey ? "confirmed" : "HANDOVER_ENDED");
        }
        assertThat(count("test_keys")).isOne();
        assertThat(count("handover_tasks WHERE version=1")).isEqualTo(5);
    }

    private String attempt(long actor, String requestKey, CountDownLatch ready) throws InterruptedException {
        ready.countDown();
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        try {
            HandoverEndResponse result = service.end(actor, "ho_A", requestKey);
            assertThat(result.handoverId()).isEqualTo("ho_A");
            assertThat(result.status()).isEqualTo(HandoverEndResponse.Status.ENDED);
            assertThat(result.endedAt()).isEqualTo("2027-01-02T00:00:00.123456+09:00");
            if (result.clearedTaskIds().isEmpty()) {
                return "confirmed";
            }
            assertThat(result.clearedTaskIds()).containsExactly("tk_a", "tk_b", "tk_done", "tk_expired");
            return "changed";
        } catch (HandoverEndException e) {
            return e.getCode().name();
        }
    }

    private int count(String condition) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + condition, Integer.class);
    }
}
