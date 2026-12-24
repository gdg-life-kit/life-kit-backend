package com.lifekit.backend.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.lifekit.backend.life.service.LifeEncryptionService;
import com.lifekit.backend.snapshot.SnapshotContext;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///progress_idempotency",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.flyway.locations=classpath:db/migration,classpath:db/backend-b",
        "lifekit.rate-limit.limits[LINK_04]=3",
        "lifekit.rate-limit.windows[LINK_04]=10m"
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProgressIdempotencyIntegrationTest {

    private static final String NOTE = "{\"type\":\"NOTE\",\"note\":\"진행 기록\"}";
    private static final String COMPLETE = "{\"type\":\"COMPLETE\"}";

    @Autowired JdbcTemplate db;
    @Autowired TaskAccessTokenService tokens;
    @Autowired LifeEncryptionService encryption;
    @Autowired JsonMapper json;
    private MockMvc mvc;

    @BeforeAll
    void prepare(@Autowired WebApplicationContext context, @Autowired FilterChainProxy chain) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(chain).build();
        db.update("""
                INSERT INTO users(id, public_id, name, phone_number, account_type, created_at, updated_at)
                VALUES (1, 'user_a', 'owner', 'dummy-a', 'GENERAL', NOW(), NOW())
                """);
        db.update("INSERT INTO contacts(id, user_id, name, phone_number) VALUES (1, 1, 'recipient', 'dummy')");
        db.update("""
                INSERT INTO handovers(id, public_id, owner_id, initiated_by, handover_type, situation, started_at)
                VALUES (1, 'ho_A', 1, 1, 'SELF', 'EMERGENCY', UTC_TIMESTAMP(6))
                """);
        db.update("""
                INSERT INTO handover_recipients(id, handover_id, contact_id, recipient_name, recipient_phone_number)
                VALUES (1, 1, 1, 'recipient', 'dummy')
                """);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void simultaneousRetriesCommitOneRecordAndOneKey(boolean complete) throws Exception {
        long task = complete ? 6 : 1;
        String token = acceptedTask(task);
        String body = complete ? COMPLETE : NOTE;
        String key = UUID.randomUUID().toString();
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<JsonNode> call = () -> {
                start.await(10, TimeUnit.SECONDS);
                return write(token, key, body, 201);
            };
            var first = pool.submit(call);
            var second = pool.submit(call);
            var saved = first.get(20, TimeUnit.SECONDS);
            assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(saved);
            assertThat(saved.get("records").size()).isOne();
            assertThat(saved.at("/sharedInfo/0/value").asString()).isEqualTo("test-value");
        }
        var conflict = write(token, key, complete ? NOTE : COMPLETE, 409);
        assertThat(conflict.get("code").asString()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertStored(task, complete ? "COMPLETED" : "IN_PROGRESS", 1);
    }

    @Test
    void failedResponseRollsBackStateRecordAndKeyButCountsTowardLimit() throws Exception {
        String token = acceptedTask(2);
        String key = UUID.randomUUID().toString();
        // 진행 기록을 쓴 다음 응답을 만드는 과정에서만 실패하도록 사본을 교체한다.
        String original = db.queryForObject("SELECT value_ciphertext FROM handover_task_fields WHERE handover_task_id=2",
                String.class);
        db.update("UPDATE handover_task_fields SET value_ciphertext='invalid' WHERE handover_task_id=2");
        assertThat(write(token, key, NOTE, 500).get("code").asString()).isEqualTo("INTERNAL_ERROR");
        assertStored(2, "ACCEPTED", 0);

        db.update("UPDATE handover_task_fields SET value_ciphertext=? WHERE handover_task_id=2", original);
        var saved = write(token, key, NOTE, 201);
        assertThat(write(token, key, NOTE, 201)).isEqualTo(saved);
        assertThat(write(token, UUID.randomUUID().toString(), COMPLETE, 429).get("code").asString())
                .isEqualTo("TOO_MANY_REQUESTS");
        assertStored(2, "IN_PROGRESS", 1);
    }

    @Test
    void replayReadsCurrentStateAndRechecksAccessBeforeComparingBody() throws Exception {
        String token = acceptedTask(3);
        String note = UUID.randomUUID().toString();
        String complete = UUID.randomUUID().toString();
        write(token, note, NOTE, 201);
        var done = write(token, complete, COMPLETE, 201);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(write(token, note, NOTE, 201)).isEqualTo(done);
        // 한도 소진 후에도 회수된 링크에 기존 키나 본문 일치 여부를 노출하지 않는다.
        assertThat(tokens.revokeForTasks(Set.of(3L))).isOne();
        assertThat(write(token, note, COMPLETE, 410).get("code").asString()).isEqualTo("ACCESS_ENDED");
        assertStored(3, "COMPLETED", 2);
    }

    @Test
    void sameKeyAndRateLimitAreIsolatedByTaskToken() throws Exception {
        String first = acceptedTask(4);
        String second = acceptedTask(5);
        String key = UUID.randomUUID().toString();
        for (int i = 0; i < 3; i++) {
            write(first, key, NOTE, 201);
        }
        write(first, key, NOTE, 429);
        var other = write(second, key, COMPLETE, 201);
        assertThat(other.get("requestId").asString()).isEqualTo("rq_5");
        assertThat(write(second, key, COMPLETE, 201)).isEqualTo(other);
        assertStored(4, "IN_PROGRESS", 1);
        assertStored(5, "COMPLETED", 1);
    }

    private JsonNode write(String token, String key, String body, int expected) throws Exception {
        var response = mvc.perform(post("/api/v1/guest/request/records")
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", key)
                        .contentType("application/json").content(body))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(expected);
        return json.readTree(response.getContentAsByteArray());
    }

    private void assertStored(long task, String status, int count) {
        assertThat(db.queryForObject("SELECT status FROM handover_tasks WHERE id=?", String.class, task))
                .isEqualTo(status);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM task_progress_logs WHERE handover_task_id=?",
                Integer.class, task)).isEqualTo(count);
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM idempotency_keys k JOIN task_access_tokens a ON a.id=k.actor_id
                WHERE k.actor_type='TASK_LINK' AND a.handover_task_id=?
                """, Integer.class, task)).isEqualTo(count);
    }

    private String acceptedTask(long id) {
        db.update("""
                INSERT INTO task_templates(id, public_id, user_id, contact_id, category, title)
                VALUES (?, ?, 1, 1, 'HOME', '업무')
                """, id, "tk_" + id);
        var deadline = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);
        db.update("""
                INSERT INTO handover_tasks(id, public_id, handover_recipient_id, task_template_id, title, share_until)
                VALUES (?, ?, 1, ?, '업무', ?)
                """, id, "rq_" + id, id, deadline);
        var context = new SnapshotContext(id, UUID.randomUUID().toString());
        db.update("""
                INSERT INTO handover_task_fields(handover_task_id, snapshot_uid, label_ciphertext, value_ciphertext)
                VALUES (?, ?, ?, ?)
                """, id, context.uid(), encryption.encrypt("test-label", context.label()),
                encryption.encrypt("test-value", context.value()));
        String token = tokens.issue(id, deadline).forDelivery();
        db.update("UPDATE handover_tasks SET status='ACCEPTED', accepted_at=UTC_TIMESTAMP(6) WHERE id=?", id);
        return token;
    }
}
