package com.lifekit.backend.handover.end.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.handover.end.web.HandoverEndController;
import com.lifekit.backend.handover.end.web.HandoverEndExceptionHandler;
import com.lifekit.backend.user.repository.UserRepository;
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
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///handover_end_http",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Import(EndTestConfig.class)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/handover-end/schema.sql")
@Sql("/handover-end/data.sql")
class HandoverEndHttpTest {

    private static final String ROOT = "/api/v1/handovers/ho_A/end";
    private static final String HEADER = "Idempotency-Key";
    private final String key = UUID.randomUUID().toString();

    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired WebApplicationContext context;
    @MockitoBean Clock clock;
    private MockMvc mvc;

    @BeforeEach
    void prepare() {
        // 보안 필터 이후의 인증 주체를 주입한다. 요청별 서비스 트랜잭션은 실제로 커밋하거나 롤백한다.
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(clock.instant()).thenReturn(Instant.parse("2027-01-01T15:00:00.123456789Z"));
        jdbc.update("DELETE FROM users");
        jdbc.update("""
                INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
                (1, 'user_a', '소유자', 'dummy-a', 'GENERAL', NOW(), NOW()),
                (2, 'user_b', '대리인', 'dummy-b', 'GENERAL', NOW(), NOW()),
                (3, 'user_c', '회원', 'dummy-c', 'GENERAL', NOW(), NOW())
                """);
    }

    @ParameterizedTest
    @ValueSource(strings = {"user_a", "user_b"})
    void endsOnceAndReplaysOnlyConfirmation(String actor) throws Exception {
        mvc.perform(request(actor)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"handoverId":"ho_A","status":"ENDED","endedAt":"2027-01-02T00:00:00.123456+09:00",
                         "clearedTaskIds":["tk_a","tk_b","tk_done","tk_expired"]}
                        """, org.springframework.test.json.JsonCompareMode.STRICT));
        error(post(ROOT).principal(member(actor)).header(HEADER, UUID.randomUUID().toString()),
                409, "HANDOVER_ENDED");
        jdbc.update("UPDATE delegations SET status='REVOKED'");
        when(clock.instant()).thenReturn(Instant.parse("2027-01-02T15:00:00Z"));
        mvc.perform(request(actor)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"handoverId":"ho_A","status":"ENDED","endedAt":"2027-01-02T00:00:00.123456+09:00",
                         "clearedTaskIds":[]}
                        """, org.springframework.test.json.JsonCompareMode.STRICT));
        error(request("user_c"), 403, "FORBIDDEN");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_keys", Integer.class)).isOne();
    }

    @Test
    void rejectsInvalidRequestsBeforeEnding() throws Exception {
        var owner = member("user_a");
        error(post(ROOT).principal(owner), 400, "INVALID_INPUT");
        error(post(ROOT).principal(owner).header(HEADER, "invalid"), 400, "INVALID_INPUT");
        error(request("user_a").header(HEADER, key), 400, "INVALID_INPUT");
        error(request("user_a").contentType("application/json").content("{}"), 400, "INVALID_INPUT");
        error(post("/api/v1/handovers/bad.id/end").principal(owner).header(HEADER, key), 400, "INVALID_INPUT");
        error(post("/api/v1/handovers/unknown/end").principal(owner).header(HEADER, key), 404, "NOT_FOUND");
        assertNotEnded();
    }

    @Test
    void verifiesActorAndActiveConnection() throws Exception {
        error(request("user_c").param("memberId", "1").param("role", "OWNER"), 403, "FORBIDDEN");
        jdbc.update("UPDATE delegations SET status='REVOKED'");
        error(request("user_b"), 403, "FORBIDDEN");
        assertNotEnded();
    }

    @Test
    void requiresAuthenticatedActiveMember() throws Exception {
        error(post(ROOT).header(HEADER, key), 401, "AUTH_REQUIRED");
        error(post(ROOT).principal(authenticated("task-link")).header(HEADER, key), 401, "AUTH_REQUIRED");
        error(post(ROOT).principal(authenticated(jwt("user_a", "task-link"))).header(HEADER, key),
                401, "AUTH_REQUIRED");
        error(post(ROOT).principal(UsernamePasswordAuthenticationToken.unauthenticated(
                jwt("user_a", "life-kit-member"), null)).header(HEADER, key), 401, "AUTH_REQUIRED");
        error(request("USER_A"), 401, "AUTH_REQUIRED");
        error(request("unknown"), 401, "AUTH_REQUIRED");
        jdbc.update("UPDATE users SET status='WITHDRAWN' WHERE id=1");
        error(request("user_a"), 401, "AUTH_REQUIRED");
        assertNotEnded();
    }

    @Test
    void distinguishesKeyConflictAndHidesInternalFailure() throws Exception {
        var service = mock(HandoverEndService.class);
        when(service.end(1, "ho_A", key))
                .thenThrow(new HandoverEndException(HandoverEndException.Code.IDEMPOTENCY_KEY_REUSED))
                .thenThrow(new IllegalStateException("private-marker"));
        mvc = MockMvcBuilders.standaloneSetup(new HandoverEndController(service, users))
                .setControllerAdvice(new HandoverEndExceptionHandler()).build();
        error(request("user_a"), 409, "IDEMPOTENCY_KEY_REUSED");
        error(request("user_a"), 500, "INTERNAL_ERROR");
    }

    private MockHttpServletRequestBuilder request(String subject) {
        return post(ROOT).principal(member(subject)).header(HEADER, key);
    }

    private void assertNotEnded() {
        assertThat(jdbc.queryForObject("SELECT status FROM handovers WHERE id=1", String.class)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_keys", Integer.class)).isZero();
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
        assertThat(response.getContentAsString()).doesNotContain(key, "private-marker", "dummy-a");
    }
}
