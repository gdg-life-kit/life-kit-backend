package com.lifekit.backend.handover.start.service;

import static com.lifekit.backend.handover.start.service.StartException.Code.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.handover.start.dto.StartInput;
import com.lifekit.backend.handover.start.dto.Started;
import com.lifekit.backend.life.service.LifeEncryptionService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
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
import org.springframework.test.context.jdbc.Sql;
import tools.jackson.databind.json.JsonMapper;

@org.springframework.test.annotation.DirtiesContext
@SpringBootTest
@Import(StartTestConfig.class)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/start/participants.sql")
@Sql("/start/data.sql")
class HandoverStartIntegrationTest {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///handover_start");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired HandoverStartService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired LifeEncryptionService encryption;
    @Autowired JsonMapper json;
    @MockitoBean Clock clock;
    @MockitoBean StartRateLimiter limiter;

    private static final Instant DEADLINE = Instant.parse("2027-01-01T15:00:00Z");
    private final String key = UUID.randomUUID().toString();
    private final StartInput input = new StartInput(3, List.of("tk_32", "tk_31", "tk_33"));

    @BeforeEach
    void prepare() {
        StartTestConfig.encryptSource(jdbc, encryption);
        when(clock.instant()).thenReturn(DEADLINE.minusSeconds(30));
    }

    @Test
    void snapshotsInSelectionOrderAndQueuesEachTaskOnce() {
        Started result = start();
        assertThat(result.requests()).extracting(Started.Request::title).containsExactly("two", "one", "three");
        assertThat(result.requests()).extracting(Started.Request::requestId).doesNotHaveDuplicates()
                .allMatch(id -> id.startsWith("rq_"));
        assertThat(result.requests().get(1).expiresAt()).hasToString("2027-01-02T00:00+09:00");
        assertThat(count("handovers WHERE owner_id=1 AND initiated_by=2 AND delegation_id=10 "
                + "AND status='ACTIVE' AND situation='EMERGENCY' AND handover_type='DELEGATE' "
                + "AND started_at='2027-01-01 14:59:30'")).isOne();
        assertThat(count("handover_recipients")).isEqualTo(2);
        assertThat(count("handover_tasks WHERE status='PENDING'")).isEqualTo(3);
        assertThat(count("test_sms WHERE status='QUEUED'")).isEqualTo(3);
        assertThat(count("test_sms WHERE destination='dummyA'")).isEqualTo(2);
        assertThat(count("handover_task_fields")).isEqualTo(2);
        var rows = jdbc.queryForList("SELECT * FROM handover_task_fields WHERE life_entry_id=51");
        assertThat(rows).hasSize(2);
        for (var row : rows) {
            String prefix = "handover:" + row.get("handover_task_id") + ":" + row.get("snapshot_uid") + ":";
            assertThat(encryption.decrypt((String) row.get("label_ciphertext"), prefix + "label")).isEqualTo("공유 항목");
            assertThat(encryption.decrypt((String) row.get("value_ciphertext"), prefix + "value")).isEqualTo("공유 값");
        }
        String body = json.writeValueAsString(result);
        assertThat(body).contains("ACTIVE", "PENDING", "QUEUED", "nameA", "+09:00")
                .doesNotContain("internal", "dummy", "source", "tk_", "ownerId", "snapshot", key);
        assertThat(result.toString() + result.requests() + input).doesNotContain("nameA", "one", "tk_");
    }

    @Test
    void retriesUseInitialSnapshotsButAlwaysCheckAccessAndRateLimit() {
        var original = start();
        jdbc.update("UPDATE contacts SET name='changed'");
        jdbc.update("UPDATE task_templates SET title='changed'");
        jdbc.update("UPDATE delegations SET settings_version=4");
        jdbc.update("UPDATE handover_tasks SET status='ACCEPTED'");
        jdbc.update("UPDATE test_sms SET status='SENT'");
        assertThat(start()).isEqualTo(original);
        verify(limiter, times(2)).check(2);
        reject(IDEMPOTENCY_KEY_REUSED, () -> service.start(2, "dl_A", key,
                new StartInput(3, List.of("tk_31", "tk_32", "tk_33"))));
        reject(HANDOVER_ACTIVE, () -> service.start(2, "dl_A", UUID.randomUUID().toString(), input));
        jdbc.update("UPDATE delegations SET status='REVOKED'");
        reject(TASK_NOT_ALLOWED, this::start);
        assertThat(count("test_sms")).isEqualTo(3);
        doThrow(new StartException(TOO_MANY_REQUESTS)).when(limiter).check(2);
        reject(TOO_MANY_REQUESTS, this::start);
    }

    @Test
    void endedHandoverBlocksReplayButAllowsNewKey() {
        var previous = start();
        jdbc.update("UPDATE handovers SET status='ENDED'");
        reject(TASK_NOT_ALLOWED, this::start);
        var next = service.start(2, "dl_A", UUID.randomUUID().toString(), new StartInput(3, List.of("tk_33")));
        assertThat(next.handoverId()).isNotEqualTo(previous.handoverId());
        assertThat(count("handover_task_fields")).isEqualTo(2);
        assertThat(count("test_sms")).isEqualTo(4);
    }

    @Test
    void validatesActorHeaderPathAndVersion() {
        reject(AUTH_REQUIRED, () -> service.start(0, "dl_A", key, input));
        reject(INVALID_INPUT, () -> service.start(2, "dl/A", key, input));
        reject(INVALID_INPUT, () -> service.start(2, "dl_A", "1-2-3-4-5", input));
        reject(INVALID_INPUT, () -> service.start(2, "dl_A", null, input));
        reject(INVALID_INPUT, () -> service.start(2, "dl_A", key, null));
        verifyNoInteractions(limiter);
        reject(NOT_FOUND, () -> service.start(2, "dl_a", key, input));
        reject(TASK_NOT_ALLOWED, () -> service.start(1, "dl_A", key, input));
        reject(TASK_NOT_ALLOWED, () -> service.start(3, "dl_A", key, input));
        reject(SETTINGS_CHANGED, () -> service.start(2, "dl_A", key, new StartInput(2, input.taskIds())));
        assertEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE delegations SET status='REVOKED'",
            "UPDATE delegations SET status='PENDING' WHERE id=10",
            "UPDATE delegations SET status='PENDING_VERIFICATION' WHERE id=10",
            "UPDATE delegations SET status='REJECTED'",
            "DELETE FROM delegation_permissions WHERE delegation_id=10 AND task_template_id=31",
            "UPDATE delegation_permissions SET revoked_at=NOW() WHERE task_template_id=31",
            "UPDATE task_templates SET deleted_at=NOW() WHERE id=31",
            "UPDATE task_templates SET user_id=9 WHERE id=31",
            "UPDATE task_templates SET public_id='TK_31' WHERE id=31",
            "UPDATE contacts SET user_id=9 WHERE id=21",
            "UPDATE life_entries SET owner_id=9 WHERE id=51"
    })
    void rejectsWholeSelection(String sql) {
        jdbc.update(sql);
        reject(TASK_NOT_ALLOWED, this::start);
        assertEmpty();
    }

    @Test
    void rejectsDeletedTemplateAfterRemovingItsReferences() {
        jdbc.update("DELETE FROM task_share_fields WHERE share_setting_id=41");
        jdbc.update("DELETE FROM task_share_settings WHERE id=41");
        jdbc.update("DELETE FROM delegation_permissions WHERE task_template_id=31");
        jdbc.update("DELETE FROM task_templates WHERE id=31");
        reject(TASK_NOT_ALLOWED, this::start);
        assertEmpty();
    }

    @Test
    void preventsDeletingReferencedLifeEntry() {
        // V8은 공유 항목이 참조하는 생활 정보의 삭제를 DB에서 차단한다.
        assertThatThrownBy(() -> jdbc.update("DELETE FROM life_entries WHERE id=51"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertEmpty();
    }

    @Test
    void rejectsMissingOrElapsedDeadlineEvenDuringReservation() {
        when(clock.instant()).thenReturn(DEADLINE, DEADLINE.plusSeconds(1), DEADLINE.minusNanos(1000), DEADLINE);
        reject(SHARE_DATE_PASSED, this::start);
        reject(SHARE_DATE_PASSED, this::start);
        reject(SHARE_DATE_PASSED, this::start);
        verify(clock, times(4)).instant();
        assertEmpty();
        when(clock.instant()).thenReturn(DEADLINE.minusNanos(1000));
        jdbc.update("UPDATE task_share_settings SET share_until=NULL WHERE id=41");
        reject(SHARE_DATE_PASSED, this::start);
        assertEmpty();
        jdbc.update("UPDATE task_share_settings SET share_until='2027-01-01 15:00:00' WHERE id=41");
        assertThat(start().requests()).hasSize(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "handovers status <> 'ACTIVE'",
            "handover_recipients recipient_name <> 'nameB'",
            "handover_tasks title <> 'three'",
            "handover_task_fields label_ciphertext IS NULL",
            "test_sms destination <> 'dummyB'",
            "test_keys result_id IS NULL"
    })
    void rollsBackEveryWriteAndReleasesKey(String constraint) {
        var parts = constraint.split(" ", 2);
        jdbc.execute("ALTER TABLE " + parts[0] + " ADD CONSTRAINT fail_step CHECK (" + parts[1] + ")");
        try {
            reject(INTERNAL_ERROR, this::start);
            assertEmpty();
        } finally {
            jdbc.execute("ALTER TABLE " + parts[0] + " DROP CHECK fail_step");
        }
        assertThat(start().requests()).hasSize(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"other:le_A:value", "user_a:other:value", "user_a:le_A:label"})
    void mismatchedSourceContextRollsBackRequestsAndSms(String context) {
        jdbc.update("UPDATE life_entries SET value_ciphertext=? WHERE id=51", encryption.encrypt("값", context));
        reject(INTERNAL_ERROR, this::start);
        assertEmpty();
    }

    @Test
    void cipherFailureDoesNotLeavePartialData() {
        jdbc.update("UPDATE life_entries SET value_ciphertext='invalid-ciphertext' WHERE id=51");
        reject(INTERNAL_ERROR, this::start);
        assertEmpty();
    }

    @RepeatedTest(10)
    void revokedDelegateCannotWinConcurrentStart() throws Exception {
        assertConcurrentStarts("revokedLink");
    }

    @ParameterizedTest
    @ValueSource(strings = {"sameKey", "otherKey"})
    void concurrentStartsForSameOwner(String scenario) throws Exception {
        assertConcurrentStarts(scenario);
    }

    private void assertConcurrentStarts(String scenario) throws Exception {
        // 두 작업 스레드가 모두 준비된 뒤에 시작해야 직렬 실행으로 경합을 놓치지 않는다.
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                gate.await(10, TimeUnit.SECONDS);
                return attempt(2, "dl_A", key);
            });
            var second = pool.submit(() -> {
                gate.await(10, TimeUnit.SECONDS);
                return switch (scenario) {
                    case "sameKey" -> attempt(2, "dl_A", key);
                    case "otherKey" -> attempt(2, "dl_A", UUID.randomUUID().toString());
                    default -> attempt(3, "dl_B", key);
                };
            });

            var a = first.get(15, TimeUnit.SECONDS);
            var b = second.get(15, TimeUnit.SECONDS);
            String id = jdbc.queryForObject("SELECT public_id FROM handovers", String.class);
            if (scenario.equals("revokedLink")) {
                assertThat(a).isEqualTo(id);
                assertThat(b).isEqualTo("TASK_NOT_ALLOWED");
            } else {
                assertThat(List.of(a, b)).containsExactlyInAnyOrder(id, scenario.equals("sameKey") ? id : "HANDOVER_ACTIVE");
            }
        }
        assertThat(count("handover_tasks")).isOne();
        assertThat(count("test_keys")).isOne();
        assertThat(count("test_sms")).isOne();
    }

    private String attempt(long actor, String link, String requestKey) {
        try {
            return service.start(actor, link, requestKey, new StartInput(3, List.of("tk_31"))).handoverId();
        } catch (StartException e) {
            return e.getCode().name();
        }
    }

    private Started start() {
        return service.start(2, "dl_A", key, input);
    }

    private void reject(StartException.Code code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOf(StartException.class).hasMessage(code.name()).hasNoCause();
    }

    private void assertEmpty() {
        for (String table : List.of("test_keys", "handovers", "handover_recipients", "handover_tasks",
                "handover_task_fields", "test_sms")) {
            assertThat(count(table)).as(table).isZero();
        }
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
