package com.lifekit.backend.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import com.lifekit.backend.work.dto.WorkResponse.SharedField;
import com.lifekit.backend.work.service.SnapshotDecryptor;
import java.time.LocalDate;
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
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///preview_status",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "lifekit.rate-limit.limits.link-01=5"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/link-rate/references.sql", "/preview-status/extend.sql",
        "/db/migration/V12__create_task_access_tokens.sql", "/db/migration/V14__create_idempotency_keys.sql",
        "/db/migration/V17__create_access_logs.sql", "/db/migration/V15__create_notification_settings.sql",
        "/db/migration/V16__create_notifications.sql"
})
@Sql(statements = {
        "DELETE FROM notifications", "DELETE FROM access_logs", "DELETE FROM idempotency_keys",
        "DELETE FROM task_progress_logs", "DELETE FROM task_access_tokens", "DELETE FROM handover_task_fields",
        "DELETE FROM handover_tasks", "UPDATE handovers SET status='ACTIVE'"
})
class PreviewStatusIntegrationTest {

    private static final String ROOT = "/api/v1/guest/request";
    private static final String NOTE = """
            {"type":"NOTE","note":"진행 메모"}
            """;
    private static final String COMPLETE = """
            {"type":"COMPLETE"}
            """;

    @Autowired JdbcTemplate jdbc;
    @Autowired TaskAccessTokenService tokens;
    @MockitoBean SnapshotDecryptor decryptor;
    private MockMvc mvc;
    private IssuedToken first;
    private IssuedToken second;
    private final LocalDateTime deadline = LocalDate.now(ZoneOffset.UTC).plusDays(1).atTime(15, 0);

    @BeforeEach
    void prepare(@Autowired WebApplicationContext context) {
        // 요청별 트랜잭션을 실제로 커밋한다. #14 필터는 제외하고 #29 인터셉터부터 실행한다.
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(decryptor.decrypt(any())).thenReturn(new SharedField("공개 항목", "가상 값"));
        first = issue(1);
        second = issue(2);
    }

    private IssuedToken issue(long id) {
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id,
                                            title, status, share_until)
                VALUES (?, ?, 1, ?, ?, 'PENDING', ?)
                """, id, "rq_" + id, id, "업무" + id, deadline);
        jdbc.update("INSERT INTO handover_task_fields VALUES (?, ?, ?, 'encoded-label', 'encoded-value')",
                id, id, "field-" + id);
        return tokens.issue(id, deadline);
    }

    private ResultActions preview(IssuedToken token) throws Exception {
        return mvc.perform(get(ROOT).header("Authorization", "Bearer " + token.forDelivery()))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    private void expectPreview(IssuedToken token, int id, String expected) throws Exception {
        // 수락 이후에도 LINK-01은 공개 사본이나 진행 기록을 포함하지 않는다.
        preview(token).andExpect(status().isOk()).andExpect(content().json("""
                {"requestId":"rq_%d","ownerName":"소유자","title":"업무%d",
                 "status":"%s","expiresAt":"%sT00:00:00+09:00"}
                """.formatted(id, id, expected, deadline.toLocalDate().plusDays(1)), JsonCompareMode.STRICT));
    }

    private ResultActions decide(IssuedToken token, String decision) throws Exception {
        return mvc.perform(post(ROOT + "/decision").header("Authorization", "Bearer " + token.forDelivery())
                .contentType("application/json").content("{\"decision\":\"" + decision + "\"}"));
    }

    private ResultActions record(String key, String body) throws Exception {
        return mvc.perform(post(ROOT + "/records").header("Authorization", "Bearer " + first.forDelivery())
                .header("Idempotency-Key", key).contentType("application/json").content(body));
    }

    private void assertHistory(int records, int reads, int notifications) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_progress_logs", Integer.class)).isEqualTo(records);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM access_logs", Integer.class)).isEqualTo(reads);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications", Integer.class)).isEqualTo(notifications);
    }

    @Test
    void previewFollowsCommittedWritesWithoutReadingSharedFields() throws Exception {
        expectPreview(first, 1, "PENDING");
        decide(first, "ACCEPT").andExpect(status().isOk());
        expectPreview(first, 1, "ACCEPTED");
        verifyNoInteractions(decryptor);
        assertHistory(0, 0, 0);

        String key = UUID.randomUUID().toString();
        record(key, NOTE).andExpect(status().isCreated());
        expectPreview(first, 1, "IN_PROGRESS");
        record(UUID.randomUUID().toString(), COMPLETE).andExpect(status().isCreated());
        expectPreview(first, 1, "COMPLETED");
        record(key, NOTE).andExpect(status().isCreated());
        expectPreview(first, 1, "COMPLETED");
        expectPreview(second, 2, "PENDING");

        // 세 번의 LINK-04 응답만 공유 사본을 열람하고, 재시도는 진행 기록을 중복 저장하지 않는다.
        verify(decryptor, times(3)).decrypt(any());
        assertHistory(2, 3, 0);
    }

    @Test
    void repeatedRejectedPreviewKeepsOneOwnerNotificationAndIsolatesSiblingTask() throws Exception {
        decide(first, "REJECT").andExpect(status().isOk());
        expectPreview(first, 1, "REJECTED");
        decide(first, "REJECT").andExpect(status().isOk());
        decide(first, "ACCEPT").andExpect(status().isConflict());
        decide(second, "ACCEPT").andExpect(status().isOk());
        expectPreview(second, 2, "ACCEPTED");
        expectPreview(first, 1, "REJECTED");
        verifyNoInteractions(decryptor);
        assertHistory(0, 0, 1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM notifications WHERE notification_type='TASK_REJECTED'
                AND user_id=11 AND task_template_id=1 AND is_read=FALSE
                """, Integer.class)).isOne();
    }

    @Test
    void failedCompletionLeavesLastCommittedStateVisible() throws Exception {
        decide(first, "ACCEPT").andExpect(status().isOk());
        record(UUID.randomUUID().toString(), NOTE).andExpect(status().isCreated());
        String key = UUID.randomUUID().toString();
        doThrow(new IllegalStateException()).doReturn(new SharedField("공개 항목", "가상 값"))
                .when(decryptor).decrypt(any());
        record(key, COMPLETE).andExpect(status().isInternalServerError());
        expectPreview(first, 1, "IN_PROGRESS");
        assertHistory(1, 1, 0);
        record(key, COMPLETE).andExpect(status().isCreated());
        expectPreview(first, 1, "COMPLETED");
        assertHistory(2, 2, 0);
    }

    @Test
    void expirationAndHandoverEndOverrideLastResponse() throws Exception {
        decide(first, "ACCEPT").andExpect(status().isOk());
        record(UUID.randomUUID().toString(), COMPLETE).andExpect(status().isCreated());
        decide(second, "REJECT").andExpect(status().isOk());
        jdbc.update("UPDATE handover_tasks SET share_until=UTC_TIMESTAMP(6) WHERE id=1");
        expectEnded(first);
        expectPreview(second, 2, "REJECTED");
        jdbc.update("UPDATE handovers SET status='ENDED'");
        expectEnded(second);
        assertHistory(1, 1, 1);
    }

    private void expectEnded(IssuedToken token) throws Exception {
        preview(token).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("ACCESS_ENDED"))
                .andExpect(jsonPath("$.requestId").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.title").doesNotHaveJsonPath());
    }

    @Test
    void changingStatusDoesNotResetTokenQuota() throws Exception {
        expectPreview(first, 1, "PENDING");
        decide(first, "ACCEPT").andExpect(status().isOk());
        for (int i = 0; i < 4; i++) {
            expectPreview(first, 1, "ACCEPTED");
        }
        preview(first).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
        expectPreview(second, 2, "PENDING");
        assertHistory(0, 0, 0);
    }
}
