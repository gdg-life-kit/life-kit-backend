package com.lifekit.backend.preview.web;

import static com.lifekit.backend.preview.service.PreviewException.Code.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.preview.service.PreviewAuthorizer;
import com.lifekit.backend.preview.service.PreviewException;
import com.lifekit.backend.preview.service.PreviewRateLimiter;
import com.lifekit.backend.preview.service.PreviewRequestService;
import com.lifekit.backend.preview.service.TaskPreviewService;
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
        "spring.datasource.url=jdbc:tc:mysql:8.4:///preview_http",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/link/participants.sql")
class TaskPreviewHttpTest {

    private static final String PATH = "/api/v1/guest/request";
    private static final String CREDENTIAL = "taskLinkCredential";
    private static final String AUTHORIZATION = "Authorization";
    private final String linkA = randomBearer();
    private final String linkB = randomBearer();


    @Autowired WebApplicationContext context;
    @Autowired HttpServletRequest request;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean Clock clock;
    @MockitoBean PreviewAuthorizer authorizer;
    @MockitoBean PreviewRateLimiter limiter;

    private MockMvc mvc;

    @BeforeEach
    void prepare() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(clock.instant()).thenReturn(Instant.parse("2027-01-24T14:00:00Z"));
        // 권한 대역은 두 가상 헤더만 구분하고 #29 인터셉터의 요청 속성은 건드리지 않는다.
        when(authorizer.authorizePreview()).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            String header = request.getHeader(AUTHORIZATION);
            if (linkA.equals(header)) return 31L;
            if (linkB.equals(header)) return 32L;
            throw new PreviewException(INVALID_LINK);
        });
        jdbc.update("UPDATE handovers SET status='ACTIVE'");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
                VALUES (1, 'rq_a', 1, 1, '첫 업무', 'PENDING', '2027-01-24 15:00:00'),
                       (2, 'rq_b', 1, 2, '둘째 업무', 'ACCEPTED', '2027-01-24 15:00:00')
                """);
        jdbc.update("""
                INSERT INTO task_access_tokens(id, handover_task_id, token_hash, created_at, expires_at) VALUES
                (31, 1, SHA2(UUID(),256), '2027-01-01', '2027-01-24 14:50:00'), (32, 2, SHA2(UUID(),256), '2027-01-01', '2027-01-24 15:00:00')
                """);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "ACCEPTED", "IN_PROGRESS", "COMPLETED", "REJECTED"})
    void returnsOnlyFiveFieldsWithoutChangingTasks(String state) throws Exception {
        jdbc.update("UPDATE handover_tasks SET status=? WHERE id=1", state);
        var before = jdbc.queryForList("SELECT * FROM handover_tasks ORDER BY id");
        for (int i = 0; i < 2; i++) {
            mvc.perform(link().param("tokenId", "32").param("requestId", "rq_b"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(content().json("""
                            {"requestId":"rq_a","ownerName":"소유자","title":"첫 업무","status":"%s",
                             "expiresAt":"2027-01-24T23:50:00+09:00"}
                            """.formatted(state), JsonCompareMode.STRICT));
        }
        verify(authorizer, times(2)).authorizePreview();
        verify(limiter, times(2)).checkTaskLink(31);
        mvc.perform(get(PATH).header(AUTHORIZATION, linkB)).andExpect(jsonPath("$.requestId").value("rq_b"));
        assertThat(jdbc.queryForList("SELECT * FROM handover_tasks ORDER BY id")).isEqualTo(before);
    }

    @Test
    void missingHeaderCannotBeReplacedByMemberOrRequestParameters() throws Exception {
        error(get(PATH), 401, "INVALID_LINK");
        error(get(PATH).principal(() -> "member").param("tokenId", "31").param(CREDENTIAL, "31"),
                401, "INVALID_LINK");
    }

    @Test
    void memberOrExternalIdsCannotReplaceTaskLink() throws Exception {
        error(get(PATH).header(AUTHORIZATION, randomBearer()), 401, "INVALID_LINK");
        error(get(PATH).header(AUTHORIZATION, randomBearer())
                .principal(() -> "member").param("tokenId", "31").param(CREDENTIAL, "31"),
                401, "INVALID_LINK");
        verify(limiter, times(2)).checkInvalidLink();
        verifyNoMoreInteractions(limiter);
    }

    @Test
    void doesNotCountForbiddenOrExpiredAccessAsInvalid() throws Exception {
        doThrow(new PreviewException(REQUEST_FORBIDDEN), new PreviewException(ACCESS_ENDED))
                .when(authorizer).authorizePreview();
        error(link(), 403, "REQUEST_FORBIDDEN");
        error(link(), 410, "ACCESS_ENDED");
        verifyNoInteractions(limiter);
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE handovers SET status='ENDED'",
            "UPDATE task_access_tokens SET revoked_at=NOW() WHERE id=31",
            "UPDATE handover_tasks SET access_revoked_at=NOW() WHERE id=1"})
    void refusesNextReadAfterAccessEnds(String sql) throws Exception {
        mvc.perform(link()).andExpect(status().isOk());
        jdbc.update(sql);
        error(link(), 410, "ACCESS_ENDED");
        verify(limiter, never()).checkInvalidLink();
    }

    @Test
    void rejectsAtTokenDeadline() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2027-01-24T14:50:00Z"));
        error(link(), 410, "ACCESS_ENDED");
    }

    @Test
    void blocksLimitedRequestsBeforeReadingTask() throws Exception {
        jdbc.update("UPDATE handovers SET status='ENDED'");
        doThrow(new PreviewException(TOO_MANY_REQUESTS)).when(limiter).checkTaskLink(31);
        doThrow(new PreviewException(TOO_MANY_REQUESTS)).when(limiter).checkInvalidLink();
        error(link(), 429, "TOO_MANY_REQUESTS");
        error(get(PATH).header(AUTHORIZATION, randomBearer()), 429, "TOO_MANY_REQUESTS");
    }

    @Test
    void hidesInternalFailures() throws Exception {
        doThrow(new IllegalStateException("private-marker")).when(authorizer).authorizePreview();
        error(link(), 500, "INTERNAL_ERROR");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void missingIntegrationNeverBypassesChecks(boolean missingLimiter) throws Exception {
        var factory = new DefaultListableBeanFactory();
        if (missingLimiter) {
            factory.registerSingleton("auth", (PreviewAuthorizer) () -> 31L);
        } else {
            factory.registerSingleton("limits", limiter);
        }
        var previews = mock(TaskPreviewService.class);
        var service = new PreviewRequestService(factory.getBeanProvider(PreviewAuthorizer.class),
                factory.getBeanProvider(PreviewRateLimiter.class), previews);
        mvc = MockMvcBuilders.standaloneSetup(new TaskPreviewController(service))
                .setControllerAdvice(new PreviewExceptionHandler()).build();
        error(link(), 500, "INTERNAL_ERROR");
        verifyNoInteractions(previews);
    }

    private MockHttpServletRequestBuilder link() {
        return get(PATH).header(AUTHORIZATION, linkA);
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
