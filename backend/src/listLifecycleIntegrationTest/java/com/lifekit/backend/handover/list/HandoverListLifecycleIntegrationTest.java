package com.lifekit.backend.handover.list;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.handover.start.service.SnapshotCipher;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///list_lifecycle",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/list-lifecycle/schema.sql")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        "ALTER TABLE handovers ADD ended_at DATETIME(6), ADD ended_by BIGINT",
        "ALTER TABLE handover_tasks ADD access_revoked_at DATETIME(6), ADD version BIGINT NOT NULL DEFAULT 0",
        "ALTER TABLE task_share_settings ADD expiry_notified_at DATETIME(6) INVISIBLE, ADD updated_at DATETIME(6) INVISIBLE",
        "CREATE TABLE task_progress_logs (id BIGINT PRIMARY KEY)"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/list-lifecycle/create_idempotency_keys.sql", "/list-lifecycle/create_task_access_tokens.sql",
        "/list-lifecycle/create_sms_messages.sql"
})
@Sql(statements = {"DELETE FROM sms_messages", "DELETE FROM task_access_tokens", "DELETE FROM idempotency_keys"})
@Sql("/list-lifecycle/data.sql")
class HandoverListLifecycleIntegrationTest {

    private static final String ROOT = "/api/v1/handovers";
    private final String startKey = UUID.randomUUID().toString();
    private final String endKey = UUID.randomUUID().toString();

    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @MockitoBean SnapshotCipher cipher;
    private MockMvc mvc;

    @BeforeEach
    void prepare(@Autowired WebApplicationContext context) {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(cipher.reencrypt(anyLong(), any(), anyString())).thenReturn(new SnapshotCipher.Encrypted("label", "value"));
        jdbc.update("UPDATE task_share_settings SET share_until = UTC_TIMESTAMP(6) + INTERVAL 1 DAY");
        // #46의 회원별 한도가 다른 테스트에 영향을 주지 않도록 실행자 ID를 매번 새로 발급한다.
        jdbc.update("DELETE FROM users");
        jdbc.update("""
                INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
                (1, 'owner', '소유자', 'dummy-a', 'GENERAL', NOW(), NOW()),
                (NULL, 'first', '대리인A', 'dummy-b', 'GENERAL', NOW(), NOW()),
                (NULL, 'second', '대리인B', 'dummy-c', 'GENERAL', NOW(), NOW())
                """);
        jdbc.update("UPDATE delegations SET delegate_id = (SELECT id FROM users WHERE public_id='first') WHERE id=10");
        jdbc.update("UPDATE delegations SET delegate_id = (SELECT id FROM users WHERE public_id='second') WHERE id=11");
    }

    private Authentication member(String subject) {
        var jwt = Jwt.withTokenValue(UUID.randomUUID().toString()).header("typ", "JWT")
                .subject(subject).audience(List.of("life-kit-member")).build();
        return UsernamePasswordAuthenticationToken.authenticated(jwt, null, List.of());
    }

    private ResultActions start(String subject, String link, String key) throws Exception {
        return mvc.perform(post("/api/v1/delegations/{id}/handovers", link).principal(member(subject))
                .header("Idempotency-Key", key).contentType("application/json")
                .content("""
                        {"settingsVersion":3,"taskIds":["tk_31"]}
                        """));
    }

    private String created(ResultActions result) throws Exception {
        var response = result.andExpect(status().isCreated()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).get("handoverId").asString();
    }

    private ResultActions end(String subject, String id) throws Exception {
        return mvc.perform(post(ROOT + "/{id}/end", id).principal(member(subject)).header("Idempotency-Key", endKey));
    }

    // 요청마다 새 트랜잭션으로 읽어 실제 커밋·롤백 결과만 확인한다.
    private JsonNode items(String subject) throws Exception {
        var response = mvc.perform(get(ROOT).principal(member(subject))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse();
        var rows = json.readTree(response.getContentAsByteArray()).get("items");
        assertThat(rows.isArray()).isTrue();
        return rows;
    }

    private void summary(JsonNode item, String id, String state, String role) {
        assertThat(item.size()).isEqualTo(5);
        assertThat(item.get("handoverId").asString()).isEqualTo(id);
        assertThat(item.get("ownerName").asString()).isEqualTo("소유자");
        assertThat(item.get("status").asString()).isEqualTo(state);
        assertThat(item.get("myRole").asString()).isEqualTo(role);
        assertThat(OffsetDateTime.parse(item.get("startedAt").asString()).getOffset()).isEqualTo(ZoneOffset.ofHours(9));
    }

    @Test
    void delegateReplayDoesNotDuplicateOrReopenHistory() throws Exception {
        assertThat(items("owner").size()).isZero();
        String id = created(start("first", "dl_A", startKey));
        assertThat(created(start("first", "dl_A", startKey))).isEqualTo(id);
        var active = items("owner");
        assertThat(active.size()).isOne();
        summary(active.get(0), id, "ACTIVE", "OWNER");
        summary(items("first").get(0), id, "ACTIVE", "DELEGATE");
        assertThat(items("second").size()).isZero();

        end("first", id).andExpect(status().isOk());
        end("first", id).andExpect(status().isOk());
        start("first", "dl_A", startKey).andExpect(status().isForbidden());
        var history = items("owner");
        assertThat(history.size()).isOne();
        summary(history.get(0), id, "ENDED", "OWNER");
        assertThat(history.get(0).get("startedAt")).isEqualTo(active.get(0).get("startedAt"));
        assertThat(items("first").size()).isZero();
    }

    @Test
    void ownerKeepsNewestFirstAcrossDifferentDelegates() throws Exception {
        String old = created(start("first", "dl_A", startKey));
        end("second", old).andExpect(status().isForbidden());
        summary(items("first").get(0), old, "ACTIVE", "DELEGATE");
        end("owner", old).andExpect(status().isOk());
        // 종료로 초기화된 공유 기한만 재설정하고 두 번째 연결에서 새 인계를 시작한다.
        jdbc.update("UPDATE task_share_settings SET share_until=UTC_TIMESTAMP(6) + INTERVAL 2 DAY WHERE task_template_id=31");
        String current = created(start("second", "dl_B", UUID.randomUUID().toString()));
        var history = items("owner");
        assertThat(history.size()).isEqualTo(2);
        summary(history.get(0), current, "ACTIVE", "OWNER");
        summary(history.get(1), old, "ENDED", "OWNER");
        assertThat(items("first").size()).isZero();
        var delegate = items("second");
        assertThat(delegate.size()).isOne();
        summary(delegate.get(0), current, "ACTIVE", "DELEGATE");
    }

    @Test
    void reconnectDoesNotRestoreAccessToThePreviousHandover() throws Exception {
        String id = created(start("first", "dl_A", startKey));
        jdbc.update("UPDATE delegations SET status='REVOKED' WHERE id=10");
        assertThat(items("first").size()).isZero();
        jdbc.update("""
                INSERT INTO delegations SELECT 12, 'dl_C', owner_id, delegate_id, 'ACTIVE', settings_version
                FROM delegations WHERE id=10
                """);
        assertThat(items("first").size()).isZero();
        end("first", id).andExpect(status().isForbidden());
        summary(items("owner").get(0), id, "ACTIVE", "OWNER");
        end("owner", id).andExpect(status().isOk());
        summary(items("owner").get(0), id, "ENDED", "OWNER");
    }

    @Test
    void failedStartAndEndAreInvisibleUntilSameKeyRetryCommits() throws Exception {
        // 인계 INSERT 뒤 사본 저장과 종료 시 원본 기한 초기화에서 각각 실패를 유도한다.
        when(cipher.reencrypt(anyLong(), any(), anyString())).thenThrow(new IllegalStateException())
                .thenReturn(new SnapshotCipher.Encrypted("label", "value"));
        start("first", "dl_A", startKey).andExpect(status().isInternalServerError());
        assertThat(items("owner").size()).isZero();
        assertThat(items("first").size()).isZero();
        String id = created(start("first", "dl_A", startKey));
        jdbc.execute("ALTER TABLE task_share_settings ADD CONSTRAINT keep_until CHECK (share_until IS NOT NULL)");
        try {
            end("owner", id).andExpect(status().isInternalServerError());
            summary(items("owner").get(0), id, "ACTIVE", "OWNER");
            summary(items("first").get(0), id, "ACTIVE", "DELEGATE");
        } finally {
            jdbc.execute("ALTER TABLE task_share_settings DROP CHECK keep_until");
        }
        end("owner", id).andExpect(status().isOk());
        assertThat(items("first").size()).isZero();
        summary(items("owner").get(0), id, "ENDED", "OWNER");
    }
}
