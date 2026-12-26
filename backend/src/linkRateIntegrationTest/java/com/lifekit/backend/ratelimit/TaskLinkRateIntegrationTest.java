package com.lifekit.backend.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.decision.service.TaskRejectionNotifier;
import com.lifekit.backend.idempotency.service.IdempotencyService;
import com.lifekit.backend.progress.service.SharedInfoReader;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///link_rate",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "CORS_ALLOWED_ORIGINS=https://life-kit-front.vercel.app,http://localhost:5173",
        "lifekit.rate-limit.limits.link-01=1", "lifekit.rate-limit.limits.link-02=1",
        "lifekit.rate-limit.limits.link-04=2", "lifekit.rate-limit.limits.invalid-link=2"
})
@ActiveProfiles("dev")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/link-rate/references.sql")
class TaskLinkRateIntegrationTest {

    private static final String ROOT = "/api/v1/guest/request";
    private static final String DECISION = ROOT + "/decision";
    private static final String RECORDS = ROOT + "/records";

    @Autowired TaskAccessTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean TaskRejectionNotifier notifier;
    @MockitoBean SharedInfoReader fields;
    @MockitoSpyBean IdempotencyService idempotency;
    @Autowired MockMvc mvc;

    @BeforeEach
    void prepare() {
        when(fields.read(anyLong(), anyLong())).thenReturn(List.of());
    }

    private IssuedToken issue(long taskId) {
        var until = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).truncatedTo(ChronoUnit.MICROS);
        jdbc.update("""
                INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title)
                VALUES (?, ?, 11, 1, 'HOME', '업무')
                """, taskId, "tk_" + taskId);
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
                VALUES (?, ?, 1, ?, '업무', 'PENDING', ?)
                """, taskId, "rq_" + taskId, taskId, until);
        return tokens.issue(taskId, until);
    }

    private MockHttpServletRequestBuilder authorize(MockHttpServletRequestBuilder request, IssuedToken token) {
        return request.header("Authorization", "Bearer " + token.forDelivery());
    }

    private MockHttpServletRequestBuilder decide(IssuedToken token) {
        return authorize(post(DECISION), token).contentType("application/json").content("{\"decision\":\"ACCEPT\"}");
    }

    private MockHttpServletRequestBuilder record(IssuedToken token, String key) {
        return authorize(post(RECORDS), token).header("Idempotency-Key", key)
                .contentType("application/json").content("{\"type\":\"NOTE\",\"note\":\"기록\"}");
    }

    private void blocked(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request.header("Origin", "https://life-kit-front.vercel.app"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://life-kit-front.vercel.app"))
                .andExpect(header().exists("Retry-After"))
                .andExpect(header().string("Access-Control-Expose-Headers", "Retry-After"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void authenticatesBeforeApplyingSeparateLimitsForTokenAndOperation() throws Exception {
        var first = issue(1);
        var second = issue(2);
        mvc.perform(authorize(get(ROOT), first)).andExpect(status().isOk());
        blocked(authorize(get(ROOT), first));
        mvc.perform(authorize(get(ROOT), second)).andExpect(status().isOk());
        mvc.perform(decide(first)).andExpect(status().isOk());
        blocked(decide(first));
        assertThat(jdbc.queryForObject("SELECT version FROM handover_tasks WHERE id=1", Long.class)).isOne();
        tokens.revokeForTasks(Set.of(1L));
        mvc.perform(authorize(get(ROOT), first)).andExpect(status().isGone());
    }

    @Test
    void rolledBackDecisionConsumesQuotaAndNextDecisionCannotChangeTask() throws Exception {
        var token = issue(3);
        doThrow(new IllegalStateException()).when(notifier).notifyOwner(3);
        mvc.perform(authorize(post(DECISION), token).contentType("application/json")
                .content("{\"decision\":\"REJECT\"}")).andExpect(status().isInternalServerError());
        blocked(decide(token));
        verify(notifier).notifyOwner(3);
        assertThat(jdbc.queryForObject("SELECT status FROM handover_tasks WHERE id=3", String.class)).isEqualTo("PENDING");
    }

    @Test
    void replayCountsOncePerRequestAndExcessDoesNotReachIdempotency() throws Exception {
        var token = issue(4);
        mvc.perform(decide(token)).andExpect(status().isOk());
        var key = UUID.randomUUID().toString();
        mvc.perform(record(token, key)).andExpect(status().isCreated());
        mvc.perform(record(token, key)).andExpect(status().isCreated());
        clearInvocations(idempotency);
        blocked(record(token, key));
        blocked(record(token, UUID.randomUUID().toString()));
        verifyNoInteractions(idempotency);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_progress_logs WHERE handover_task_id=4",
                Integer.class)).isOne();
        tokens.revokeForTasks(Set.of(4L));
        mvc.perform(record(token, key)).andExpect(status().isGone());
    }

    @Test
    void invalidHeadersAndUnknownTokenShareIpQuotaButValidTokenStillWorks() throws Exception {
        var token = issue(5);
        mvc.perform(get(ROOT)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_LINK"));
        var unknown = issue(6);
        jdbc.update("DELETE FROM task_access_tokens WHERE handover_task_id=6");
        mvc.perform(decide(unknown)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_LINK"));
        blocked(post(RECORDS));
        mvc.perform(authorize(get(ROOT), token)).andExpect(status().isOk());
    }

    @Test
    void expiredRevokedAndForbiddenRequestsDoNotConsumeInvalidLinkQuota() throws Exception {
        var token = issue(7);
        var expired = issue(8);
        var revoked = issue(9);
        jdbc.update("UPDATE handover_tasks SET share_until=UTC_TIMESTAMP(6) WHERE id=8");
        tokens.revokeForTasks(Set.of(9L));
        mvc.perform(peer(record(token, UUID.randomUUID().toString()))).andExpect(status().isForbidden());
        mvc.perform(peer(authorize(get(ROOT), expired))).andExpect(status().isGone());
        mvc.perform(peer(authorize(get(ROOT), revoked))).andExpect(status().isGone());
        mvc.perform(peer(get(ROOT))).andExpect(status().isUnauthorized());
        mvc.perform(peer(get(ROOT))).andExpect(status().isUnauthorized());
        blocked(peer(get(ROOT)));
    }

    private MockHttpServletRequestBuilder peer(MockHttpServletRequestBuilder builder) {
        return builder.with(request -> {
            request.setRemoteAddr("192.0.2.15");
            return request;
        });
    }
}
