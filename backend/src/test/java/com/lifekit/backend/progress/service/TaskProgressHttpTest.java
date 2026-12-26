package com.lifekit.backend.progress.service;

import static com.lifekit.backend.progress.service.ProgressException.Code.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.progress.web.ProgressExceptionHandler;
import com.lifekit.backend.progress.web.TaskProgressController;
import jakarta.servlet.http.HttpServletRequest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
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
        "spring.datasource.url=jdbc:tc:mysql:8.4:///progress_http",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Import(ProgressTestConfig.class)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {"/link/participants.sql", "/progress/references.sql"})
class TaskProgressHttpTest {

    private static final String PATH = "/api/v1/guest/request/records";
    private static final String HEADER = "Idempotency-Key";
    private static final String CREDENTIAL = "taskLinkCredential";
    private static final String AUTHORIZATION = "Authorization";
    private final String linkA = randomBearer();
    private final String linkB = randomBearer();
    private static final String NOTE = "{\"type\":\"NOTE\",\"note\":\"진행 예시\"}";
    private static final String DONE = "{\"type\":\"COMPLETE\"}";
    private final String key = UUID.randomUUID().toString();

    @Autowired WebApplicationContext context;
    @Autowired HttpServletRequest request;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean Clock clock;
    @MockitoBean ProgressAuthorizer authorizer;
    @MockitoBean ProgressRateLimiter limiter;
    private MockMvc mvc;

    @BeforeEach
    void prepare() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(clock.instant()).thenReturn(Instant.parse("2027-01-24T14:00:00Z"));
        // 권한 대역은 두 가상 헤더만 구분하고 #29 인터셉터의 요청 속성은 건드리지 않는다.
        when(authorizer.authorizeProgress()).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            String header = request.getHeader(AUTHORIZATION);
            if (linkA.equals(header)) return 7L;
            if (linkB.equals(header)) return 8L;
            throw new ProgressException(INVALID_LINK);
        });
        jdbc.update("DELETE FROM test_keys");
        jdbc.update("DELETE FROM task_progress_logs");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("UPDATE delegations SET status='ACTIVE'");
        jdbc.update("UPDATE handovers SET status='ACTIVE'");
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, title, handover_recipient_id, task_template_id, status, share_until)
                VALUES (3, 'rq_a', '업무 A', 1, 1, 'ACCEPTED', '2027-01-24 15:00:00'),
                       (4, 'rq_b', '업무 B', 1, 2, 'ACCEPTED', '2027-01-24 15:00:00')
                """);
        jdbc.update("""
                INSERT INTO task_access_tokens(id, handover_task_id, token_hash, created_at, expires_at)
                VALUES (7, 3, SHA2(UUID(),256), '2026-01-01', '2027-01-25'),
                       (8, 4, SHA2(UUID(),256), '2026-01-01', '2027-01-25')
                """);
    }

    @Test
    void missingHeaderCannotBeReplacedByMemberOrRequestParameters() throws Exception {
        error(body(NOTE).header(HEADER, key), 401, "INVALID_LINK");
        error(body(NOTE).header(HEADER, key).principal(() -> "member").param(CREDENTIAL, "7"),
                401, "INVALID_LINK");
    }

    @Test
    void replayAfterCompletionReturnsCurrentWorkWithoutAppending() throws Exception {
        mvc.perform(write(key, NOTE)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"));
        var doneKey = UUID.randomUUID().toString();
        var completed = """
                {"requestId":"rq_a","title":"업무 A","status":"COMPLETED","expiresAt":"2027-01-25T00:00:00+09:00",
                 "sharedInfo":[{"label":"예시 항목","value":"가상 값"}],"records":[
                   {"type":"NOTE","note":"진행 예시","createdAt":"2027-01-24T23:00:00+09:00"},
                   {"type":"COMPLETE","createdAt":"2027-01-24T23:00:00+09:00"}]}
                """;
        for (var call : java.util.List.of(write(doneKey, DONE), write(doneKey, DONE), write(key, NOTE))) {
            mvc.perform(call).andExpect(status().isCreated())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(content().json(completed, JsonCompareMode.STRICT));
        }
        verify(authorizer, times(4)).authorizeProgress();
        verify(limiter, times(4)).checkTaskLink(7);
        error(write(UUID.randomUUID().toString(), NOTE), 409, "WORK_COMPLETED");
        error(write(key, DONE), 409, "IDEMPOTENCY_KEY_REUSED");
        assertCounts(2);
    }

    @Test
    void scopesSameKeyAndResponsesToVerifiedTask() throws Exception {
        mvc.perform(write(key, NOTE).param("tokenId", "8").param("requestId", "rq_b"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.requestId").value("rq_a"));
        mvc.perform(body(DONE).header(AUTHORIZATION, linkB).header(HEADER, key))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.requestId").value("rq_b"))
                .andExpect(jsonPath("$.sharedInfo").isEmpty())
                .andExpect(jsonPath("$.records.length()").value(1))
                .andExpect(jsonPath("$.records[0].type").value("COMPLETE"));
        assertCounts(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "null", "{}", "{\"type\":\"NOTE\"}", "{\"type\":\"NOTE\",\"note\":\" \"}",
            "{\"type\":\"COMPLETE\",\"note\":null}", "{\"type\":\"COMPLETE\",\"requestId\":\"rq_b\"}"})
    void rejectsInvalidBody(String input) throws Exception {
        error(write(key, input), 400, "INVALID_INPUT");
        assertCounts(0);
    }

    @Test
    void requiresExactlyOneUuid() throws Exception {
        error(body(NOTE).header(AUTHORIZATION, linkA), 400, "INVALID_INPUT");
        error(write("invalid", NOTE), 400, "INVALID_INPUT");
        error(write(key, NOTE).header(HEADER, key), 400, "INVALID_INPUT");
        assertCounts(0);
    }

    @Test
    void requiresTaskLink() throws Exception {
        error(body(NOTE).header(HEADER, key).header(AUTHORIZATION, randomBearer()), 401, "INVALID_LINK");
        error(body(NOTE).header(HEADER, key).header(AUTHORIZATION, randomBearer())
                .principal(() -> "member").param(CREDENTIAL, "7"), 401, "INVALID_LINK");
        verify(limiter, times(2)).checkInvalidLink();
        verifyNoMoreInteractions(limiter);
        assertCounts(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "REJECTED"})
    void rejectsBeforeAcceptance(String state) throws Exception {
        jdbc.update("UPDATE handover_tasks SET status=? WHERE id=3", state);
        error(write(key, DONE), 403, "REQUEST_FORBIDDEN");
        assertCounts(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE handovers SET status='ENDED'", "UPDATE delegations SET status='REVOKED'",
            "UPDATE task_access_tokens SET revoked_at=NOW() WHERE id=7",
            "UPDATE task_access_tokens SET expires_at='2027-01-24 14:00:00' WHERE id=7",
            "UPDATE handover_tasks SET share_until='2027-01-24 14:00:00' WHERE id=3"})
    void deniesReplayAndConflictLookupAfterAccessEnds(String change) throws Exception {
        mvc.perform(write(key, NOTE)).andExpect(status().isCreated());
        jdbc.update(change);
        error(write(key, NOTE), 410, "ACCESS_ENDED");
        error(write(key, DONE), 410, "ACCESS_ENDED");
        assertCounts(1);
    }

    @Test
    void limitsNewRequestsAndRetriesBeforeProcessing() throws Exception {
        mvc.perform(write(key, NOTE)).andExpect(status().isCreated());
        doThrow(new ProgressException(TOO_MANY_REQUESTS)).when(limiter).checkTaskLink(7);
        doThrow(new ProgressException(TOO_MANY_REQUESTS)).when(limiter).checkInvalidLink();
        error(write(key, NOTE), 429, "TOO_MANY_REQUESTS");
        error(write(UUID.randomUUID().toString(), DONE), 429, "TOO_MANY_REQUESTS");
        error(body(DONE).header(HEADER, key).header(AUTHORIZATION, randomBearer()), 429, "TOO_MANY_REQUESTS");
        assertCounts(1);
        assertThat(taskStatus()).isEqualTo("IN_PROGRESS");
    }

    @Test
    void rollsBackFailedResultSaveAndAllowsRetry() throws Exception {
        jdbc.execute("ALTER TABLE test_keys ADD CONSTRAINT fail_result CHECK (record_id IS NULL)");
        try {
            error(write(key, DONE), 500, "INTERNAL_ERROR");
            assertCounts(0);
            assertThat(taskStatus()).isEqualTo("ACCEPTED");
        } finally {
            jdbc.execute("ALTER TABLE test_keys DROP CHECK fail_result");
        }
        mvc.perform(write(key, DONE)).andExpect(status().isCreated());
        assertCounts(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void missingIntegrationCannotBypassChecks(boolean missingLimiter) throws Exception {
        var factory = new DefaultListableBeanFactory();
        if (missingLimiter) {
            factory.registerSingleton("auth", (ProgressAuthorizer) () -> 7L);
        } else {
            factory.registerSingleton("limits", limiter);
        }
        var progress = mock(TaskProgressService.class);
        var service = new ProgressRequestService(factory.getBeanProvider(ProgressAuthorizer.class),
                factory.getBeanProvider(ProgressRateLimiter.class), progress);
        mvc = MockMvcBuilders.standaloneSetup(new TaskProgressController(service))
                .setControllerAdvice(new ProgressExceptionHandler()).build();
        error(write(key, DONE), 500, "INTERNAL_ERROR");
        verifyNoInteractions(progress);
    }

    private void assertCounts(int expected) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_progress_logs", Integer.class)).isEqualTo(expected);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM test_keys", Integer.class)).isEqualTo(expected);
    }

    private String taskStatus() {
        return jdbc.queryForObject("SELECT status FROM handover_tasks WHERE id=3", String.class);
    }

    private MockHttpServletRequestBuilder body(String input) {
        return post(PATH).contentType("application/json").content(input);
    }

    private MockHttpServletRequestBuilder write(String uuid, String input) {
        return body(input).header(AUTHORIZATION, linkA).header(HEADER, uuid);
    }

    private void error(MockHttpServletRequestBuilder call, int statusCode, String code) throws Exception {
        var response = mvc.perform(call).andExpect(status().is(statusCode))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andExpect(jsonPath("$.sharedInfo").doesNotExist())
                .andExpect(jsonPath("$.records").doesNotExist()).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain(key, "fail_result", "rq_a", "진행 예시", "가상 값");
    }

    // #29의 헤더 검사를 통과할 수 있는 일회용 값만 만들고 실제 토큰은 저장하지 않는다.
    private static String randomBearer() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return "Bearer " + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
