package com.lifekit.backend.handover.detail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.decision.service.TaskRejectionNotifier;
import com.lifekit.backend.progress.dto.WorkResponse;
import com.lifekit.backend.progress.service.SharedInfoReader;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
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
        "spring.datasource.url=jdbc:tc:mysql:8.4:///detail_task",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/handover-detail/references.sql", "/db/migration/V12__create_task_access_tokens.sql",
        "/db/migration/V13__create_sms_messages.sql"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        // #58 조회용 참조 테이블에 #48·#50의 실제 쓰기 열을 보완한다.
        "ALTER TABLE handover_tasks ADD accepted_at DATETIME(6), ADD rejected_at DATETIME(6), "
                + "ADD rejection_reason VARCHAR(255), ADD completed_at DATETIME(6), ADD access_revoked_at DATETIME(6), "
                + "ADD updated_at DATETIME(6), ADD version BIGINT NOT NULL DEFAULT 0",
        "ALTER TABLE task_progress_logs MODIFY id BIGINT NOT NULL AUTO_INCREMENT, "
                + "ADD previous_status VARCHAR(20) NOT NULL, ADD changed_status VARCHAR(20) NOT NULL",
        "INSERT INTO delegations VALUES (10, 1, 2, 'ACTIVE')",
        "INSERT INTO handovers VALUES (1, 'ho_A', 1, 2, 10, 'ACTIVE', UTC_TIMESTAMP(6))",
        "INSERT INTO handover_recipients VALUES (1, 1, '담당A')"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/db/migration/V14__create_idempotency_keys.sql")
@Sql(statements = {
        "DELETE FROM idempotency_keys", "DELETE FROM task_progress_logs", "DELETE FROM sms_messages",
        "DELETE FROM task_access_tokens", "DELETE FROM handover_tasks", "UPDATE delegations SET status='ACTIVE'"
})
class HandoverTaskDetailIntegrationTest {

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
    @MockitoBean SharedInfoReader fields;
    private MockMvc mvc;
    private IssuedToken first;
    private IssuedToken second;

    @BeforeEach
    void prepare(@Autowired WebApplicationContext context) {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(fields.read(anyLong(), anyLong())).thenReturn(List.of(new WorkResponse.SharedField("label", "private-marker")));
        first = issue(11);
        second = issue(12);
    }

    private IssuedToken issue(long id) {
        var until = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);
        jdbc.update("""
                INSERT INTO handover_tasks (id, handover_recipient_id, public_id, title, status, share_until)
                VALUES (?, 1, ?, '업무', 'PENDING', ?)
                """, id, "rq_" + id, until);
        jdbc.update("""
                INSERT INTO sms_messages (handover_task_id, message_type, recipient_phone_number, status)
                VALUES (?, 'TASK_REQUEST', 'dummy', 'SENT')
                """, id);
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

    private ResultActions detail(String subject) throws Exception {
        var jwt = Jwt.withTokenValue(UUID.randomUUID().toString()).header("typ", "JWT")
                .subject(subject).audience(List.of("life-kit-member")).build();
        return mvc.perform(get("/api/v1/handovers/ho_A")
                .principal(UsernamePasswordAuthenticationToken.authenticated(jwt, null, List.of())));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private JsonNode requests(String subject) throws Exception {
        var detail = body(detail(subject).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")));
        assertThat(detail.toString()).doesNotContain("private-marker", "sharedInfo", "dummy", "tokenHash");
        var rows = detail.get("requests");
        assertThat(rows.size()).isEqualTo(2);
        assertThat(rows.get(0).get("requestId").asString()).isEqualTo("rq_11");
        assertThat(rows.get(1).get("requestId").asString()).isEqualTo("rq_12");
        for (var row : rows) {
            assertThat(row.get("deliveryStatus").asString()).isEqualTo("SENT");
        }
        return rows;
    }

    @Test
    void decisionsAreIndependentEvenForTheSameAssignee() throws Exception {
        decide(first, "ACCEPT").andExpect(status().isOk());
        decide(second, "REJECT").andExpect(status().isOk());
        decide(second, "REJECT").andExpect(status().isOk());
        decide(second, "ACCEPT").andExpect(status().isConflict());
        verify(notifier).notifyOwner(12L);
        var rows = requests("user_a");
        assertThat(rows.get(0).get("status").asString()).isEqualTo("ACCEPTED");
        assertThat(rows.get(1).get("status").asString()).isEqualTo("REJECTED");
        assertThat(rows.get(1).get("records").size()).isZero();
        assertThat(requests("user_b")).isEqualTo(rows);
        detail("user_c").andExpect(status().isForbidden());
    }

    @Test
    void progressAndCompletionMatchLinkResponseWithoutDuplicatingRecords() throws Exception {
        String noteKey = UUID.randomUUID().toString();
        String doneKey = UUID.randomUUID().toString();
        record(first, noteKey, NOTE).andExpect(status().isForbidden());
        decide(first, "ACCEPT").andExpect(status().isOk());
        var progress = body(record(first, noteKey, NOTE).andExpect(status().isCreated()));
        var active = requests("user_b").get(0);
        assertThat(active.get("status").asString()).isEqualTo("IN_PROGRESS");
        assertThat(active.get("records")).isEqualTo(progress.get("records"));
        record(first, noteKey, COMPLETE).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        var done = body(record(first, doneKey, COMPLETE).andExpect(status().isCreated()));
        record(first, doneKey, COMPLETE).andExpect(status().isCreated());
        record(first, UUID.randomUUID().toString(), NOTE).andExpect(status().isConflict());
        var rows = requests("user_a");
        var records = rows.get(0).get("records");
        assertThat(rows.get(0).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(records).isEqualTo(done.get("records"));
        assertThat(records.size()).isEqualTo(2);
        assertThat(records.get(0).get("note").asString()).isEqualTo("진행 기록");
        assertThat(records.get(1).get("type").asString()).isEqualTo("COMPLETE");
        assertThat(records.get(1).has("note")).isFalse();
        assertThat(rows.get(1).get("status").asString()).isEqualTo("PENDING");
        assertThat(rows.get(1).get("records").size()).isZero();
    }

    @Test
    void sameKeyOnDifferentTokensKeepsNotesSeparateAfterDisconnect() throws Exception {
        decide(first, "ACCEPT").andExpect(status().isOk());
        decide(second, "ACCEPT").andExpect(status().isOk());
        String key = UUID.randomUUID().toString();
        record(first, key, NOTE).andExpect(status().isCreated());
        record(second, key, """
                {"type":"COMPLETE","note":"완료 기록"}
                """).andExpect(status().isCreated());
        var rows = requests("user_b");
        assertThat(rows.get(0).get("records").get(0).get("note").asString()).isEqualTo("진행 기록");
        assertThat(rows.get(1).get("records").get(0).get("note").asString()).isEqualTo("완료 기록");
        jdbc.update("UPDATE delegations SET status='REVOKED'");
        detail("user_b").andExpect(status().isForbidden());
        record(first, key, NOTE).andExpect(status().isGone());
        assertThat(requests("user_a")).isEqualTo(rows);
    }

    @Test
    void failedWritesLeaveNoStatusOrRecordInDetail() throws Exception {
        doThrow(new IllegalStateException()).when(notifier).notifyOwner(12L);
        decide(second, "REJECT").andExpect(status().isInternalServerError());
        decide(first, "ACCEPT").andExpect(status().isOk());
        when(fields.read(anyLong(), anyLong())).thenThrow(new IllegalStateException());
        record(first, UUID.randomUUID().toString(), COMPLETE).andExpect(status().isInternalServerError());
        var rows = requests("user_a");
        assertThat(rows.get(0).get("status").asString()).isEqualTo("ACCEPTED");
        assertThat(rows.get(0).get("records").size()).isZero();
        assertThat(rows.get(1).get("status").asString()).isEqualTo("PENDING");
    }
}
