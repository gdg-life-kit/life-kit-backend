package com.lifekit.backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

// 실제 로그인과 별개 요청의 커밋 결과를 검증하기 위해 테스트 전체를 트랜잭션으로 감싸지 않는다.
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///session_boundary",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.flyway.locations=classpath:db/migration,classpath:db/backend-b"
})
class SessionBoundaryIntegrationTest {

    private static final String API = "/api/v1";
    private static final String LINK = API + "/guest/request";
    private static final String LIST = API + "/handovers";
    private static final String NOTIFICATIONS = API + "/me/notifications";
    private static final String SETTINGS = NOTIFICATIONS + "/settings";
    private static final String HISTORY = API + "/me/access-logs";
    private static final AtomicLong IDS = new AtomicLong();

    @Autowired JdbcTemplate db;
    @Autowired TaskAccessTokenService tokens;
    @Autowired PasswordEncoder encoder;
    @Autowired JsonMapper json;

    private MockMvc mvc;
    private final long id = IDS.incrementAndGet();
    private final String phone = "010%08d".formatted(id);
    private final String password = UUID.randomUUID().toString();
    private String member;
    private String link;

    @BeforeEach
    void prepare(@Autowired WebApplicationContext context, @Autowired FilterChainProxy security) throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        db.update("""
                INSERT INTO users(id, public_id, name, phone_number, password_hash, account_type, created_at, updated_at)
                VALUES (?, ?, 'owner', ?, ?, 'GENERAL', NOW(), NOW())
                """, id, "user_" + id, phone, encoder.encode(password));
        db.update("INSERT INTO contacts(id, user_id, name, phone_number) VALUES (?, ?, 'recipient', 'dummy')", id, id);
        db.update("""
                INSERT INTO task_templates(id, public_id, user_id, contact_id, category, title)
                VALUES (?, ?, ?, ?, 'HOME', '업무')
                """, id, "tk_" + id, id, id);
        db.update("""
                INSERT INTO handovers(id, public_id, owner_id, initiated_by, handover_type, situation, started_at)
                VALUES (?, ?, ?, ?, 'SELF', 'EMERGENCY', UTC_TIMESTAMP(6))
                """, id, "ho_" + id, id, id);
        db.update("""
                INSERT INTO handover_recipients(id, handover_id, contact_id, recipient_name, recipient_phone_number)
                VALUES (?, ?, ?, 'recipient', 'dummy')
                """, id, id, id);
        member = login();
        link = issue(id);
    }

    private String login() throws Exception {
        var response = mvc.perform(post(API + "/auth/login").contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("phone", phone, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse();
        return "Bearer " + json.readTree(response.getContentAsByteArray()).get("accessToken").asString();
    }

    private String issue(long task) {
        var deadline = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);
        db.update("""
                INSERT INTO handover_tasks(id, public_id, handover_recipient_id, task_template_id, title, share_until)
                VALUES (?, ?, ?, ?, '업무', ?)
                """, task, "rq_" + task, id, task, deadline);
        return "Bearer " + tokens.issue(task, deadline).forDelivery();
    }

    @Test
    void logoutRevokesOnlyTheCurrentSession() throws Exception {
        String other = login();
        assertMember(member);
        mvc.perform(delete(API + "/auth/session").header(AUTHORIZATION, member))
                .andExpect(status().isNoContent());
        denyMemberRoutes(member);
        mvc.perform(get(API + "/me").header(AUTHORIZATION, member)).andExpect(status().isUnauthorized());
        assertMember(other);
        assertPreview(link, id);
        mvc.perform(decision().header(AUTHORIZATION, link)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }

    @Test
    void withdrawnMemberLosesAccessWithAnAlreadyIssuedJwt() throws Exception {
        assertMember(member);
        db.update("UPDATE users SET status='WITHDRAWN' WHERE id=?", id);
        denyMemberRoutes(member);
    }

    @Test
    void credentialsAreNotInterchangeable() throws Exception {
        assertMember(member);
        assertPreview(link, id);
        denyMemberRoutes(link);
        denyLinkRoutes(401, "INVALID_LINK", member);
        assertUnchanged();
    }

    @Test
    void mixedAuthorizationHeadersAreRejectedInEitherOrder() throws Exception {
        for (String[] pair : List.of(new String[]{member, link}, new String[]{link, member})) {
            denyMemberRoutes((Object[]) pair);
            denyLinkRoutes(401, "INVALID_LINK", (Object[]) pair);
        }
        assertUnchanged();
    }

    @Test
    void taskRevocationLeavesTheOtherTaskAndMemberSessionActive() throws Exception {
        long sibling = 1000 + id;
        db.update("""
                INSERT INTO task_templates(id, public_id, user_id, contact_id, category, title)
                VALUES (?, ?, ?, ?, 'HOME', '다른 업무')
                """, sibling, "tk_" + sibling, id, id);
        String other = issue(sibling);
        assertPreview(link, id);
        assertThat(tokens.revokeForTasks(Set.of(id))).isOne();
        denyLinkRoutes(410, "ACCESS_ENDED", link);
        assertUnchanged();
        assertPreview(other, sibling);
        assertMember(member);
    }

    private void assertMember(String jwt) throws Exception {
        mvc.perform(get(LIST).header(AUTHORIZATION, jwt)).andExpect(status().isOk());
        mvc.perform(get(NOTIFICATIONS).header(AUTHORIZATION, jwt)).andExpect(status().isOk());
    }

    private MockHttpServletRequestBuilder changeSettings() {
        return put(SETTINGS).contentType("application/json").content("""
                {"handoverEnabled":false,"expiryEnabled":true}
                """);
    }

    @Test
    void onlyActiveMemberSessionCanChangeSettingsAndReadHistory() throws Exception {
        String other = login();
        mvc.perform(delete(API + "/auth/session").header(AUTHORIZATION, member))
                .andExpect(status().isNoContent());
        for (String rejected : List.of(member, link)) {
            mvc.perform(changeSettings().header(AUTHORIZATION, rejected))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get(HISTORY).header(AUTHORIZATION, rejected))
                    .andExpect(status().isUnauthorized());
        }
        // 거절된 요청은 설정을 변경할 수 없고 다른 정상 세션은 그대로 사용할 수 있다.
        mvc.perform(get(SETTINGS).header(AUTHORIZATION, other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.handoverEnabled").value(true));
        mvc.perform(changeSettings().header(AUTHORIZATION, other))
                .andExpect(status().isOk());
        mvc.perform(get(SETTINGS).header(AUTHORIZATION, other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.handoverEnabled").value(false));
        mvc.perform(get(HISTORY).header(AUTHORIZATION, other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    private void assertPreview(String bearer, long task) throws Exception {
        mvc.perform(get(LINK).header(AUTHORIZATION, bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.requestId").value("rq_" + task));
    }

    private MockHttpServletRequestBuilder decision() {
        return post(LINK + "/decision").contentType("application/json").content("{\"decision\":\"ACCEPT\"}");
    }

    private void denyMemberRoutes(Object... headers) throws Exception {
        for (var request : List.of(get(API + "/delegations/dl_A/tasks"), post(API + "/delegations/dl_A/handovers"),
                get(LIST), get(LIST + "/ho_" + id), post(LIST + "/ho_" + id + "/end"),
                get(NOTIFICATIONS), put(NOTIFICATIONS + "/nt_A/read"),
                get(SETTINGS), changeSettings(), get(HISTORY))) {
            mvc.perform(request.header(AUTHORIZATION, headers))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"))
                    .andExpect(header().string("Cache-Control", "no-store"));
        }
    }

    private void denyLinkRoutes(int statusCode, String code, Object... headers) throws Exception {
        for (var request : List.of(get(LINK), decision(), get(LINK + "/work"),
                post(LINK + "/records").header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType("application/json").content("{\"type\":\"COMPLETE\"}"))) {
            mvc.perform(request.header(AUTHORIZATION, headers)).andExpect(status().is(statusCode))
                    .andExpect(jsonPath("$.code").value(code))
                    .andExpect(header().string("Cache-Control", "no-store"));
        }
    }

    private void assertUnchanged() {
        assertThat(db.queryForObject("SELECT status FROM handover_tasks WHERE id=?", String.class, id))
                .isEqualTo("PENDING");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM task_progress_logs WHERE handover_task_id=?",
                Integer.class, id)).isZero();
    }
}
