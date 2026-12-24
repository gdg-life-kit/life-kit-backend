package com.lifekit.backend.handover.start.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.life.service.LifeEncryptionService;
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
        "spring.datasource.url=jdbc:tc:mysql:8.4:///handover_start_http",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Import(StartTestConfig.class)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/start/schema.sql")
@Sql("/start/data.sql")
class HandoverStartHttpTest {

    private static final String ROOT = "/api/v1/delegations/dl_A/handovers";
    private static final String HEADER = "Idempotency-Key";
    private final String key = UUID.randomUUID().toString();

    private static final String BODY = """
            {"settingsVersion":3,"taskIds":["tk_32","tk_31"]}
            """;

    @MockitoBean StartRateLimiter limiter;
    @Autowired JdbcTemplate jdbc;
    @Autowired LifeEncryptionService encryption;
    @Autowired WebApplicationContext context;
    @MockitoBean Clock clock;
    private MockMvc mvc;

    @BeforeEach
    void prepare() {
        StartTestConfig.encryptSource(jdbc, encryption);
        // 보안 필터 이후의 인증 주체를 주입한다. 요청별 서비스 트랜잭션은 실제로 커밋하거나 롤백한다.
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(clock.instant()).thenReturn(Instant.parse("2027-01-01T14:59:30Z"));
        jdbc.update("DELETE FROM users");
        jdbc.update("""
                INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at) VALUES
                (1, 'user_a', '소유자', 'dummy-a', 'GENERAL', NOW(), NOW()),
                (2, 'user_b', '대리인', 'dummy-b', 'GENERAL', NOW(), NOW()),
                (3, 'user_c', '회원', 'dummy-c', 'GENERAL', NOW(), NOW())
                """);
    }

    @Test
    void createsOneReservationPerTaskAndReplaysTheSameResponse() throws Exception {
        var response = mvc.perform(request()).andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.handoverId").isNotEmpty())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.requests.length()").value(2))
                .andExpect(jsonPath("$.requests[0].title").value("two"))
                .andExpect(jsonPath("$.requests[1].title").value("one"))
                .andExpect(jsonPath("$.requests[0].assigneeName").value("nameA"))
                .andExpect(jsonPath("$.requests[0].status").value("PENDING"))
                .andExpect(jsonPath("$.requests[0].deliveryStatus").value("QUEUED"))
                .andExpect(jsonPath("$.requests[1].expiresAt").value("2027-01-02T00:00:00+09:00"))
                .andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain(key, "dummy", "source", "internal", "tk_");
        mvc.perform(request()).andExpect(status().isCreated()).andExpect(content().string(response));
        verify(limiter, times(2)).check(2);
        assertThat(count("handovers")).isOne();
        assertThat(count("handover_recipients")).isOne();
        assertThat(count("test_sms WHERE status='QUEUED'")).isEqualTo(2);
        jdbc.update("UPDATE delegations SET status='REVOKED'");
        error(request(), 403, "TASK_NOT_ALLOWED");
    }

    @Test
    void verificationRequiredBeforeCheckingVersionOrReservingSms() throws Exception {
        jdbc.update("UPDATE delegations SET status='PENDING_VERIFICATION' WHERE id=10");
        error(request(), 403, "TASK_NOT_ALLOWED");
        error(request().content(BODY.replace(":3,", ":4,")), 403, "TASK_NOT_ALLOWED");
        assertNoStart();

        // 인증 거부는 키를 소비하지 않는다. DEL-06 이후 같은 요청으로 한 번만 예약할 수 있다.
        jdbc.update("UPDATE delegations SET status='ACTIVE' WHERE id=10");
        mvc.perform(request()).andExpect(status().isCreated());
        mvc.perform(request()).andExpect(status().isCreated());
        assertThat(count("handovers")).isOne();
        assertThat(count("test_keys")).isOne();
        assertThat(count("test_sms WHERE status='QUEUED'")).isEqualTo(2);
    }

    @Test
    void pendingVerificationBlocksReplayWithoutChangingExistingReservations() throws Exception {
        mvc.perform(request()).andExpect(status().isCreated());
        jdbc.update("UPDATE delegations SET status='PENDING_VERIFICATION' WHERE id=10");
        error(request(), 403, "TASK_NOT_ALLOWED");
        error(request().content(BODY.replace(":3,", ":4,")), 403, "TASK_NOT_ALLOWED");
        assertThat(count("handovers")).isOne();
        assertThat(count("test_keys")).isOne();
        assertThat(count("test_sms WHERE status='QUEUED'")).isEqualTo(2);
    }

    @Test
    void distinguishesKeyReuseFromAnotherStart() throws Exception {
        mvc.perform(request()).andExpect(status().isCreated());
        error(request().content(BODY.replace("\"tk_32\",", "")), 409, "IDEMPOTENCY_KEY_REUSED");
        error(json(ROOT).header(HEADER, UUID.randomUUID().toString()), 409, "HANDOVER_ACTIVE");
        assertThat(count("test_sms")).isEqualTo(2);
    }

    @Test
    void checksVersionAndDeadlineBeforeReserving() throws Exception {
        error(request().content(BODY.replace(":3,", ":4,")), 409, "SETTINGS_CHANGED");
        when(clock.instant()).thenReturn(Instant.parse("2027-01-01T15:00:00Z"));
        error(request(), 409, "SHARE_DATE_PASSED");
        assertNoStart();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "null", "{}", "{\"settingsVersion\":3,\"taskIds\":[]}",
            "{\"settingsVersion\":3,\"taskIds\":[\"tk_31\",\"tk_31\"]}",
            "{\"settingsVersion\":\"3\",\"taskIds\":[\"tk_31\"]}",
            "{\"settingsVersion\":3,\"taskIds\":[\"tk_31\"],\"memberId\":2}"})
    void rejectsInvalidJsonAndSelections(String body) throws Exception {
        error(request().content(body), 400, "INVALID_INPUT");
        assertNoStart();
    }

    @Test
    void rejectsNonJsonBodyBeforeCreatingReservations() throws Exception {
        error(request().contentType("text/plain"), 400, "INVALID_INPUT");
        assertNoStart();
    }

    @Test
    void checksPathAndExactlyOneKey() throws Exception {
        error(json(ROOT), 400, "INVALID_INPUT");
        error(json(ROOT).header(HEADER, "invalid"), 400, "INVALID_INPUT");
        error(request().header(HEADER, key), 400, "INVALID_INPUT");
        error(json("/api/v1/delegations/bad.id/handovers").header(HEADER, key), 400, "INVALID_INPUT");
        error(json("/api/v1/delegations/unknown/handovers").header(HEADER, key), 404, "NOT_FOUND");
        assertNoStart();
    }

    @Test
    void requiresActiveMemberAuthentication() throws Exception {
        error(post(ROOT).contentType("application/json").content(BODY).header(HEADER, key), 401, "AUTH_REQUIRED");
        error(request().principal(authenticated("task-link")), 401, "AUTH_REQUIRED");
        error(request().principal(authenticated(jwt("user_b", "task-link"))), 401, "AUTH_REQUIRED");
        error(request().principal(member("USER_B")), 401, "AUTH_REQUIRED");
        jdbc.update("UPDATE users SET status='WITHDRAWN' WHERE id=2");
        error(request(), 401, "AUTH_REQUIRED");
        assertNoStart();
    }

    @Test
    void rejectsOtherActorsAndPartialPermission() throws Exception {
        error(request().principal(member("user_a")).param("memberId", "2"), 403, "TASK_NOT_ALLOWED");
        error(request().principal(member("user_c")), 403, "TASK_NOT_ALLOWED");
        jdbc.update("DELETE FROM delegation_permissions WHERE task_template_id=31");
        error(request(), 403, "TASK_NOT_ALLOWED");
        assertNoStart();
    }

    @Test
    void rejectsRateLimitedRequestBeforeReservation() throws Exception {
        doThrow(new StartException(StartException.Code.TOO_MANY_REQUESTS)).when(limiter).check(2);
        error(request(), 429, "TOO_MANY_REQUESTS");
        assertNoStart();
    }

    @Test
    void failedReservationRollsBackAndAllowsSameKeyRetry() throws Exception {
        jdbc.execute("ALTER TABLE test_sms ADD CONSTRAINT fail_queue CHECK (status <> 'QUEUED')");
        try {
            error(request(), 500, "INTERNAL_ERROR");
            assertNoStart();
        } finally {
            jdbc.execute("ALTER TABLE test_sms DROP CHECK fail_queue");
        }
        mvc.perform(request()).andExpect(status().isCreated());
        assertThat(count("test_sms")).isEqualTo(2);
    }

    private void assertNoStart() {
        assertThat(count("handovers")).isZero();
        assertThat(count("test_keys")).isZero();
        assertThat(count("test_sms")).isZero();
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private MockHttpServletRequestBuilder json(String url) {
        return post(url).principal(member("user_b")).contentType("application/json").content(BODY);
    }

    private MockHttpServletRequestBuilder request() {
        return json(ROOT).header(HEADER, key);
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
                .andExpect(jsonPath("$.handoverId").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.requests").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.traceId").isNotEmpty()).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain(key, "dummy", "source", "fail_queue");
    }
}
