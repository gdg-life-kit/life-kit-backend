package com.lifekit.backend.decision.web;

import static com.lifekit.backend.decision.dto.Decision.*;
import static com.lifekit.backend.decision.service.DecisionException.Code.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.decision.service.DecisionAuthorizer;
import com.lifekit.backend.decision.service.DecisionException;
import com.lifekit.backend.decision.service.DecisionRateLimiter;
import com.lifekit.backend.decision.service.DecisionRequestService;
import com.lifekit.backend.decision.dto.Decision;
import com.lifekit.backend.decision.service.TaskDecisionService;
import com.lifekit.backend.decision.service.TaskRejectionNotifier;
import jakarta.servlet.http.HttpServletRequest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///decision_http",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {"/link/participants.sql", "/decision/references.sql"})
class TaskDecisionHttpTest {

    private static final String PATH = "/api/v1/guest/request/decision";
    private static final String CREDENTIAL = "taskLinkCredential";
    private static final String AUTHORIZATION = "Authorization";
    private final String linkA = randomBearer();
    private final String linkB = randomBearer();


    @Autowired WebApplicationContext context;
    @Autowired HttpServletRequest request;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean TaskRejectionNotifier notifier;
    @MockitoBean Clock clock;
    @MockitoBean DecisionAuthorizer authorizer;
    @MockitoBean DecisionRateLimiter limiter;

    private MockMvc mvc;

    @BeforeEach
    void prepare() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(clock.instant()).thenReturn(Instant.parse("2027-01-24T14:00:00Z"));
        // 권한 대역은 두 가상 헤더만 구분하고 #29 인터셉터의 요청 속성은 건드리지 않는다.
        when(authorizer.authorizeDecision(any())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            String header = request.getHeader(AUTHORIZATION);
            if (linkA.equals(header)) return 7L;
            if (linkB.equals(header)) return 8L;
            throw new DecisionException(INVALID_LINK);
        });
        jdbc.update("DELETE FROM test_rejections");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("UPDATE handovers SET status='ACTIVE'");
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
                VALUES (3, 'rq_a', 1, 1, 'first', 'PENDING', '2027-01-24 15:00:00'),
                       (4, 'rq_b', 1, 2, 'second', 'PENDING', '2027-01-24 15:00:00')
                """);
        jdbc.update("""
                INSERT INTO task_access_tokens(id, handover_task_id, token_hash, created_at, expires_at)
                VALUES (7, 3, SHA2(UUID(),256), '2026-01-01', '2027-01-25'),
                       (8, 4, SHA2(UUID(),256), '2026-01-01', '2027-01-25')
                """);
        doAnswer(call -> {
            jdbc.update("INSERT INTO test_rejections VALUES (?)", call.<Long>getArgument(0));
            return null;
        }).when(notifier).notifyOwner(anyLong());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACCEPT", "REJECT"})
    void replaysOnlyTheOriginalDecision(String value) throws Exception {
        var choice = Decision.valueOf(value);
        var status = choice == ACCEPT ? "ACCEPTED" : "REJECTED";
        success(choice, status);
        var saved = jdbc.queryForMap("SELECT * FROM handover_tasks WHERE id=3");
        when(clock.instant()).thenReturn(Instant.parse("2027-01-24T14:01:00Z"));
        success(choice, status);
        verify(authorizer, times(2)).authorizeDecision(choice);
        verify(limiter, times(2)).checkTaskLink(7);
        error(link(choice == ACCEPT ? REJECT : ACCEPT), 409, "REQUEST_DECIDED");
        assertThat(jdbc.queryForMap("SELECT * FROM handover_tasks WHERE id=3")).isEqualTo(saved);
        verify(notifier, times(choice == REJECT ? 1 : 0)).notifyOwner(3);
        assertThat(notifications()).isEqualTo(choice == REJECT ? 1 : 0);
    }

    @Test
    void missingHeaderCannotBeReplacedByMemberOrRequestParameters() throws Exception {
        error(body(REJECT), 401, "INVALID_LINK");
        error(body(REJECT).principal(() -> "member").param(CREDENTIAL, "7"),
                401, "INVALID_LINK");
    }

    @Test
    void choosesTaskOnlyFromVerifiedLink() throws Exception {
        mvc.perform(link(ACCEPT).param("tokenId", "8").param("requestId", "rq_b"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.requestId").value("rq_a"));
        assertThat(jdbc.queryForObject("SELECT status FROM handover_tasks WHERE id=4", String.class))
                .isEqualTo("PENDING");
        mvc.perform(body(REJECT).header(AUTHORIZATION, linkB))
                .andExpect(status().isOk()).andExpect(jsonPath("$.requestId").value("rq_b"));
        verify(notifier).notifyOwner(4);
        verify(limiter).checkTaskLink(8);
    }

    @ParameterizedTest
    @ValueSource(strings = {"IN_PROGRESS", "COMPLETED"})
    void acceptingAgainDoesNotResetProgress(String state) throws Exception {
        jdbc.update("UPDATE handover_tasks SET status=? WHERE id=3", state);
        success(ACCEPT, "ACCEPTED");
        assertThat(taskStatus()).isEqualTo(state);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "null", "{}", "{\"decision\":0}", "{\"decision\":\"accept\"}",
            "{\"decision\":\"REJECT\",\"requestId\":\"rq_b\"}"})
    void rejectsInvalidBody(String input) throws Exception {
        error(link(REJECT).content(input), 400, "INVALID_INPUT");
        assertUnchanged();
    }

    @Test
    void requiresTaskLinkAndDecisionPermission() throws Exception {
        error(body(REJECT).header(AUTHORIZATION, randomBearer()), 401, "INVALID_LINK");
        error(body(REJECT).header(AUTHORIZATION, randomBearer())
                .principal(() -> "member").param(CREDENTIAL, "7"), 401, "INVALID_LINK");
        verify(limiter, times(2)).checkInvalidLink();
        doThrow(new DecisionException(REQUEST_FORBIDDEN)).when(authorizer).authorizeDecision(REJECT);
        error(link(REJECT), 403, "REQUEST_FORBIDDEN");
        verifyNoMoreInteractions(limiter);
        assertUnchanged();
    }

    @Test
    void rateLimitStopsDecisionAndNotification() throws Exception {
        doThrow(new DecisionException(TOO_MANY_REQUESTS)).when(limiter).checkTaskLink(7);
        doThrow(new DecisionException(TOO_MANY_REQUESTS)).when(limiter).checkInvalidLink();
        error(link(REJECT), 429, "TOO_MANY_REQUESTS");
        error(body(REJECT).header(AUTHORIZATION, randomBearer()), 429, "TOO_MANY_REQUESTS");
        assertUnchanged();
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE handovers SET status='ENDED'",
            "UPDATE task_access_tokens SET revoked_at=NOW() WHERE id=7",
            "UPDATE handover_tasks SET share_until='2027-01-24 14:00:00' WHERE id=3"})
    void deniesReplayAfterAccessEnds(String sql) throws Exception {
        success(REJECT, "REJECTED");
        jdbc.update(sql);
        error(link(REJECT), 410, "ACCESS_ENDED");
        verify(limiter, never()).checkInvalidLink();
        assertThat(notifications()).isOne();
    }

    @Test
    void notificationFailureRollsBackBothWrites() throws Exception {
        doAnswer(call -> {
            jdbc.update("INSERT INTO test_rejections VALUES (3)");
            throw new IllegalStateException("private-marker");
        }).when(notifier).notifyOwner(3);
        error(link(REJECT), 500, "INTERNAL_ERROR");
        assertThat(taskStatus()).isEqualTo("PENDING");
        assertThat(notifications()).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void missingIntegrationNeverBypassesChecks(boolean missingLimiter) throws Exception {
        var factory = new DefaultListableBeanFactory();
        if (missingLimiter) {
            factory.registerSingleton("auth", (DecisionAuthorizer) choice -> 7L);
        } else {
            factory.registerSingleton("limits", limiter);
        }
        var decisions = mock(TaskDecisionService.class);
        var service = new DecisionRequestService(factory.getBeanProvider(DecisionAuthorizer.class),
                factory.getBeanProvider(DecisionRateLimiter.class), decisions);
        mvc = MockMvcBuilders.standaloneSetup(new TaskDecisionController(service))
                .setControllerAdvice(new DecisionExceptionHandler()).build();
        error(link(REJECT), 500, "INTERNAL_ERROR");
        verifyNoInteractions(decisions);
    }

    private void success(Decision choice, String expected) throws Exception {
        mvc.perform(link(choice)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"requestId":"rq_a","status":"%s"}
                        """.formatted(expected), JsonCompareMode.STRICT));
    }

    private String taskStatus() {
        return jdbc.queryForObject("SELECT status FROM handover_tasks WHERE id=3", String.class);
    }

    private int notifications() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM test_rejections", Integer.class);
    }

    private void assertUnchanged() {
        assertThat(taskStatus()).isEqualTo("PENDING");
        assertThat(notifications()).isZero();
        verifyNoInteractions(notifier);
    }

    private MockHttpServletRequestBuilder body(Decision choice) {
        return post(PATH).contentType("application/json").content("{\"decision\":\"" + choice + "\"}");
    }

    private MockHttpServletRequestBuilder link(Decision choice) {
        return body(choice).header(AUTHORIZATION, linkA);
    }

    private void error(MockHttpServletRequestBuilder call, int statusCode, String code) throws Exception {
        var response = mvc.perform(call).andExpect(status().is(statusCode))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.traceId").isNotEmpty()).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("private-marker", "rq_a", "dummy-a");
    }

    // #29의 헤더 검사를 통과할 수 있는 일회용 값만 만들고 실제 토큰은 저장하지 않는다.
    private static String randomBearer() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return "Bearer " + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
