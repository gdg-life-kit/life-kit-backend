package com.lifekit.backend.handover.detail.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

@org.springframework.test.annotation.DirtiesContext
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///handover_detail_http",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Transactional
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/handover-detail/participants.sql")
class HandoverDetailHttpTest {

    private static final String ROOT = "/api/v1/handovers/ho_A";
    @Autowired JdbcTemplate jdbc;
    @Autowired WebApplicationContext context;
    private MockMvc mvc;

    @BeforeEach
    void prepare() {
        // #14 보안 필터 이후의 MVC 계약만 검증한다. 실제 JWT 검증은 통합 단계에서 확인한다.
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        jdbc.update("INSERT INTO delegations (id, owner_id, delegate_id, status, public_id, delegate_name, created_at, updated_at) VALUES (10, 1, 2, 'ACTIVE', 'dl_10', '대리인', NOW(), NOW())");
        jdbc.update("INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, status, started_at, handover_type, situation) VALUES (1, 'ho_A', 1, 2, 10, 'ACTIVE', '2027-01-01 15:00:00', 'DELEGATE', 'EMERGENCY')");
        jdbc.update("INSERT INTO handover_recipients (id, handover_id, recipient_name, contact_id, recipient_phone_number) VALUES (1, 1, '담당A', 1, 'dummy-phone')");
        jdbc.update("""
                INSERT INTO handover_tasks (id, handover_recipient_id, public_id, title, status, share_until, task_template_id) VALUES
                (11, 1, 'rq_a', '업무A', 'COMPLETED', '2027-01-02 15:00:00', 11),
                (12, 1, 'rq_b', '업무B', 'PENDING', '2027-01-03 15:00:00', 12)
                """);
        jdbc.update("""
                INSERT INTO sms_messages (handover_task_id, message_type, recipient_phone_number, status)
                VALUES (11, 'TASK_REQUEST', 'dummy', 'SENT'), (12, 'TASK_REQUEST', 'dummy', 'FAILED')
                """);
        jdbc.update("""
                INSERT INTO task_progress_logs (id, handover_task_id, record_type, content, created_at, previous_status, changed_status) VALUES
                (1, 11, 'NOTE', 'private-marker', '2027-01-01 16:00:00', 'IN_PROGRESS', 'IN_PROGRESS'),
                (2, 11, 'COMPLETE', NULL, '2027-01-01 17:00:00', 'IN_PROGRESS', 'COMPLETED')
                """);
    }

    @ParameterizedTest
    @ValueSource(strings = {"user_a", "user_b"})
    void returnsOnlyDetailFieldsAndSeparatesTaskAndDeliveryStatus(String subject) throws Exception {
        mvc.perform(get(ROOT).principal(member(subject)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"handoverId":"ho_A","ownerName":"소유자A","status":"ACTIVE",
                         "startedAt":"2027-01-02T00:00:00+09:00","requests":[
                          {"requestId":"rq_a","title":"업무A","assigneeName":"담당A","status":"COMPLETED",
                           "deliveryStatus":"SENT","expiresAt":"2027-01-03T00:00:00+09:00","records":[
                            {"type":"NOTE","note":"private-marker","createdAt":"2027-01-02T01:00:00+09:00"},
                            {"type":"COMPLETE","createdAt":"2027-01-02T02:00:00+09:00"}]},
                          {"requestId":"rq_b","title":"업무B","assigneeName":"담당A","status":"PENDING",
                           "deliveryStatus":"FAILED","expiresAt":"2027-01-04T00:00:00+09:00","records":[]}
                        ]}
                        """, org.springframework.test.json.JsonCompareMode.STRICT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE handovers SET status='ENDED'", "UPDATE delegations SET status='REVOKED'"})
    void rechecksDelegateAccessAndKeepsOwnerHistory(String change) throws Exception {
        var delegate = member("user_b");
        mvc.perform(get(ROOT).principal(delegate)).andExpect(status().isOk());
        jdbc.update(change);
        error(get(ROOT).principal(delegate), 403, "FORBIDDEN");
        mvc.perform(get(ROOT).principal(member("user_a"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.requests[0].records[0].note").value("private-marker"));
    }

    @Test
    void distinguishesInvalidMissingAndForbidden() throws Exception {
        var actor = member("user_c");
        error(get(ROOT).principal(actor).param("memberId", "1").param("role", "OWNER"), 403, "FORBIDDEN");
        error(get("/api/v1/handovers/ho_a").principal(actor), 404, "NOT_FOUND");
        error(get("/api/v1/handovers/invalid.id").principal(actor), 400, "INVALID_INPUT");
        error(get("/api/v1/handovers/{id}", "x".repeat(65)).principal(actor), 400, "INVALID_INPUT");
    }

    @Test
    void hidesMissingSmsDataAndProgressNotes() throws Exception {
        jdbc.update("DELETE FROM sms_messages WHERE handover_task_id=12");
        error(get(ROOT).principal(member("user_a")), 500, "INTERNAL_ERROR");
    }

    @Test
    void rejectsNonMemberAuthentication() throws Exception {
        error(get(ROOT), 401, "AUTH_REQUIRED");
        error(get(ROOT).principal(authenticated("task-link")), 401, "AUTH_REQUIRED");
        error(get(ROOT).principal(authenticated(jwt("user_a", "task-link"))), 401, "AUTH_REQUIRED");
        error(get(ROOT).principal(UsernamePasswordAuthenticationToken.unauthenticated(
                jwt("user_a", "life-kit-member"), null)), 401, "AUTH_REQUIRED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown", "USER_A", "user_e"})
    void requiresExactActiveAccount(String subject) throws Exception {
        jdbc.update("UPDATE users SET status='WITHDRAWN' WHERE id=5");
        error(get(ROOT).principal(member(subject)), 401, "AUTH_REQUIRED");
    }

    private Authentication member(String subject) {
        return authenticated(jwt(subject, "life-kit-member"));
    }

    private Jwt jwt(String subject, String audience) {
        return Jwt.withTokenValue(UUID.randomUUID().toString()).header("typ", "JWT")
                .subject(subject).audience(List.of(audience)).build();
    }

    private Authentication authenticated(Object principal) {
        return UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of());
    }

    private void error(MockHttpServletRequestBuilder request, int expected, String code) throws Exception {
        var response = mvc.perform(request).andExpect(status().is(expected))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.traceId").isNotEmpty()).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("private-marker", "dummy-a");
    }
}
