package com.lifekit.backend.progress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.decision.service.TaskRejectionNotifier;
import com.lifekit.backend.handover.start.repository.StartSourceRepository.SourceField;
import com.lifekit.backend.handover.start.service.SnapshotCipher;
import com.lifekit.backend.life.service.LifeEncryptionService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///progress_work",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/link-rate/references.sql", "/db/migration/V12__create_task_access_tokens.sql",
        "/db/migration/V14__create_idempotency_keys.sql", "/db/migration/V17__create_access_logs.sql"
}, statements = """
        CREATE TABLE handover_task_fields (id BIGINT PRIMARY KEY, handover_task_id BIGINT NOT NULL,
            life_entry_id BIGINT, snapshot_uid CHAR(36) UNIQUE, label_ciphertext VARCHAR(512), value_ciphertext TEXT);
        """)
@Sql(statements = {
        "DELETE FROM access_logs", "DELETE FROM idempotency_keys", "DELETE FROM task_progress_logs",
        "DELETE FROM task_access_tokens", "DELETE FROM handover_task_fields", "DELETE FROM handover_tasks",
        "UPDATE handovers SET status='ACTIVE'"
})
class ProgressWorkIntegrationTest {

    private static final String NOTE = """
            {"type":"NOTE","note":"진행 기록"}
            """;
    private static final String COMPLETE = """
            {"type":"COMPLETE"}
            """;

    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired TaskAccessTokenService tokens;
    @MockitoBean TaskRejectionNotifier notifier;
    @Autowired LifeEncryptionService encryption;
    @Autowired SnapshotCipher cipher;
    private MockMvc mvc;
    private IssuedToken first;
    private IssuedToken second;

    @BeforeEach
    void prepare(@Autowired WebApplicationContext context) {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        first = issue(11);
        second = issue(12);
    }

    private IssuedToken issue(long id) {
        var until = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);
        jdbc.update("""
                INSERT INTO handover_tasks (id, handover_recipient_id, public_id, title, status, share_until)
                VALUES (?, 1, ?, '업무', 'PENDING', ?)
                """, id, "rq_" + id, until);
        String uid = UUID.randomUUID().toString();
        var source = new SourceField(id, 7, 11, "le_A",
                encryption.encrypt("field-" + id, "user_a:le_A:label"),
                encryption.encrypt("value-field-" + id, "user_a:le_A:value"));
        var snapshot = cipher.reencrypt(id, source, uid);
        // 원본 삭제 후에는 인계 당시 사본만으로 응답할 수 있어야 한다.
        jdbc.update("INSERT INTO handover_task_fields VALUES (?, ?, NULL, ?, ?, ?)",
                id, id, uid, snapshot.label(), snapshot.value());
        return tokens.issue(id, until);
    }

    private MockHttpServletRequestBuilder guest(IssuedToken token, String path) {
        return post("/api/v1/guest/request/" + path).contentType("application/json")
                .header("Authorization", "Bearer " + token.forDelivery());
    }

    private ResultActions decide(IssuedToken token, String decision) throws Exception {
        return mvc.perform(guest(token, "decision").content("{\"decision\":\"" + decision + "\"}"));
    }

    private ResultActions record(IssuedToken token, String key, String body) throws Exception {
        return mvc.perform(guest(token, "records").header("Idempotency-Key", key).content(body));
    }

    private JsonNode work(IssuedToken token) throws Exception {
        var response = mvc.perform(get("/api/v1/guest/request/work")
                        .header("Authorization", "Bearer " + token.forDelivery()))
                .andExpect(status().isOk()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray());
    }

    private JsonNode created(IssuedToken token, String key, String body) throws Exception {
        var response = record(token, key, body).andExpect(status().isCreated()).andReturn().getResponse();
        var result = json.readTree(response.getContentAsByteArray());
        assertThat(result.toString()).doesNotContain("v1:", "snapshot_uid");
        return result;
    }

    private int reads() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM access_logs WHERE success", Integer.class);
    }

    @Test
    void noteCompletionAndReplayMatchLatestWork() throws Exception {
        decide(first, "ACCEPT").andExpect(status().isOk());
        String key = UUID.randomUUID().toString();
        var note = created(first, key, NOTE);
        assertThat(note).isEqualTo(work(first));
        assertThat(note.at("/sharedInfo/0/value").asString()).isEqualTo("value-field-11");
        var completed = created(first, UUID.randomUUID().toString(), COMPLETE);
        assertThat(completed).isEqualTo(work(first));
        assertThat(completed.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(completed.get("records").size()).isEqualTo(2);
        assertThat(created(first, key, NOTE)).isEqualTo(completed);
        assertThat(reads()).isEqualTo(5);
        jdbc.update("UPDATE handovers SET status='ENDED'");
        record(first, key, NOTE).andExpect(status().isGone());
        assertThat(reads()).isEqualTo(5);
    }

    @Test
    void sameRecipientAndKeyCannotMixSnapshots() throws Exception {
        String key = UUID.randomUUID().toString();
        record(first, key, NOTE).andExpect(status().isForbidden());
        assertThat(reads()).isZero();
        decide(first, "ACCEPT").andExpect(status().isOk());
        decide(second, "ACCEPT").andExpect(status().isOk());
        var a = created(first, key, NOTE);
        var b = created(second, key, NOTE);
        assertThat(a.get("sharedInfo").size()).isEqualTo(1);
        assertThat(b.get("sharedInfo").size()).isEqualTo(1);
        assertThat(a.at("/sharedInfo/0/label").asString()).isEqualTo("field-11");
        assertThat(b.at("/sharedInfo/0/label").asString()).isEqualTo("field-12");
        record(first, key, COMPLETE).andExpect(status().isConflict());
        assertThat(reads()).isEqualTo(2);
    }

    @Test
    void decryptionFailureRollsBackCompletionAndAllowsRetry() throws Exception {
        decide(first, "ACCEPT").andExpect(status().isOk());
        String key = UUID.randomUUID().toString();
        String original = jdbc.queryForObject("SELECT value_ciphertext FROM handover_task_fields WHERE id=11",
                String.class);
        jdbc.update("UPDATE handover_task_fields SET value_ciphertext=label_ciphertext WHERE id=11");
        record(first, key, COMPLETE).andExpect(status().isInternalServerError());
        assertUnchanged();
        jdbc.update("UPDATE handover_task_fields SET value_ciphertext=? WHERE id=11", original);
        created(first, key, COMPLETE);
    }

    @Test
    void accessLogFailureRollsBackCompletionAndAllowsRetry() throws Exception {
        decide(first, "ACCEPT").andExpect(status().isOk());
        String key = UUID.randomUUID().toString();
        jdbc.execute("ALTER TABLE access_logs ADD CONSTRAINT reject_read CHECK (success=FALSE)");
        try {
            record(first, key, COMPLETE).andExpect(status().isInternalServerError());
            assertUnchanged();
        } finally {
            jdbc.execute("ALTER TABLE access_logs DROP CHECK reject_read");
        }
        created(first, key, COMPLETE);
    }

    private void assertUnchanged() {
        assertThat(jdbc.queryForObject("SELECT status FROM handover_tasks WHERE id=11 AND completed_at IS NULL",
                String.class)).isEqualTo("ACCEPTED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_progress_logs", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_keys", Integer.class)).isZero();
        assertThat(reads()).isZero();
    }
}
