package com.lifekit.backend.handover.allowed.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Clock;
import java.time.Instant;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

@org.springframework.test.annotation.DirtiesContext
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///allowed_tasks_http",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/allowed/participants.sql")
@Sql("/allowed/data.sql")
class AllowedTaskHttpTest {

    private static final String PATH = "/api/v1/delegations/{delegationId}/tasks";
    private static final String ROOT = "/api/v1/delegations/dl_A/tasks";
    @Autowired JdbcTemplate jdbc;
    @Autowired WebApplicationContext context;
    @MockitoBean Clock clock;
    private MockMvc mvc;

    @BeforeEach
    void prepare() {
        // #14 필터 이후의 인증 주체를 주입한다. 재조회마다 별도의 서비스 트랜잭션을 사용한다.
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(clock.instant()).thenReturn(Instant.parse("2027-01-31T14:59:59Z"));
    }

    @Test
    void exposesOnlyAllowedTaskFieldsAndCurrentSettings() throws Exception {
        mvc.perform(get(ROOT).principal(member("user_b")))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"ownerName":"소유자A","delegationId":"dl_A","settingsVersion":3,"items":[
                          {"taskId":"tk_a","title":"업무A","assigneeName":"담당A","shareEndDate":"2027-01-31"},
                          {"taskId":"tk_b","title":"업무B","assigneeName":"담당A","shareEndDate":"2027-01-31"},
                          {"taskId":"tk_c","title":"업무C","assigneeName":"담당B","shareEndDate":"2027-01-31"}]}
                        """, org.springframework.test.json.JsonCompareMode.STRICT));
    }

    @Test
    void hidesTasksUntilVerificationCompletesForThisConnection() throws Exception {
        var delegate = member("user_b");
        jdbc.update("UPDATE delegations SET status='PENDING_VERIFICATION' WHERE id=10");
        error(get(ROOT).principal(delegate), 403, "FORBIDDEN");

        // 같은 회원의 다른 ACTIVE 연결은 인증 대기 중인 연결의 권한과 무관하다.
        mvc.perform(get(PATH, "dl_B").principal(delegate))
                .andExpect(status().isOk()).andExpect(jsonPath("$.delegationId").value("dl_B"));
        jdbc.update("UPDATE delegations SET status='ACTIVE', settings_version=4 WHERE id=10");
        mvc.perform(get(ROOT).principal(delegate))
                .andExpect(status().isOk()).andExpect(jsonPath("$.settingsVersion").value(4))
                .andExpect(jsonPath("$.items.length()").value(3));
    }

    @Test
    void rechecksPermissionsVersionDeadlineAndConnection() throws Exception {
        var delegate = member("user_b");
        mvc.perform(get(ROOT).principal(delegate)).andExpect(jsonPath("$.items.length()").value(3));
        jdbc.update("UPDATE delegation_permissions SET revoked_at=NOW() WHERE task_template_id=11");
        jdbc.update("UPDATE delegations SET settings_version=4 WHERE id=10");
        mvc.perform(get(ROOT).principal(delegate)).andExpect(jsonPath("$.settingsVersion").value(4))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].taskId").value("tk_b"));
        when(clock.instant()).thenReturn(Instant.parse("2027-01-31T15:00:00Z"));
        mvc.perform(get(ROOT).principal(delegate)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"ownerName":"소유자A","delegationId":"dl_A","settingsVersion":4,"items":[]}
                        """, org.springframework.test.json.JsonCompareMode.STRICT));
        jdbc.update("UPDATE delegations SET status='REVOKED' WHERE id=10");
        error(get(ROOT).principal(delegate), 403, "FORBIDDEN");
    }

    @ParameterizedTest
    @ValueSource(strings = {"user_a", "user_d", "user_e"})
    void rejectsOwnerOtherDelegateAndUnrelatedMember(String actor) throws Exception {
        error(get(ROOT).principal(member(actor)).param("memberId", "2").param("role", "DELEGATE"),
                403, "FORBIDDEN");
    }

    @Test
    void distinguishesInvalidMissingAndInactiveConnections() throws Exception {
        var delegate = member("user_b");
        error(get(PATH, "dl.invalid").principal(delegate), 400, "INVALID_INPUT");
        error(get(PATH, "x".repeat(65)).principal(delegate), 400, "INVALID_INPUT");
        error(get(PATH, "dl_a").principal(delegate), 404, "NOT_FOUND");
        error(get(PATH, "dl_old").principal(delegate), 403, "FORBIDDEN");
    }

    @Test
    void hidesInvalidTaskData() throws Exception {
        jdbc.update("UPDATE task_templates SET title=? WHERE id=11", "private-marker".repeat(4));
        error(get(ROOT).principal(member("user_b")), 500, "INTERNAL_ERROR");
    }

    @Test
    void rejectsNonMemberAuthentication() throws Exception {
        error(get(ROOT), 401, "AUTH_REQUIRED");
        error(get(ROOT).principal(authenticated("task-link")), 401, "AUTH_REQUIRED");
        error(get(ROOT).principal(authenticated(jwt("user_b", "task-link"))), 401, "AUTH_REQUIRED");
        error(get(ROOT).principal(UsernamePasswordAuthenticationToken.unauthenticated(
                jwt("user_b", "life-kit-member"), null)), 401, "AUTH_REQUIRED");
    }

    @Test
    void requiresExactAccount() throws Exception {
        error(get(ROOT).principal(member("unknown")), 401, "AUTH_REQUIRED");
        error(get(ROOT).principal(member("USER_B")), 401, "AUTH_REQUIRED");
    }

    @Test
    @Transactional
    void rejectsWithdrawnDelegate() throws Exception {
        jdbc.update("UPDATE users SET status='WITHDRAWN' WHERE id=2");
        error(get(ROOT).principal(member("user_b")), 401, "AUTH_REQUIRED");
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
                .andExpect(jsonPath("$.ownerName").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.settingsVersion").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.traceId").isNotEmpty()).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("private-marker", "dummy-a");
    }
}
