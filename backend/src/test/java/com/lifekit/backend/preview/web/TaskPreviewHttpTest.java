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
import java.time.Clock;
import java.time.Instant;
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
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/preview/references.sql")
class TaskPreviewHttpTest {

    private static final String PATH = "/api/v1/guest/request";
    private static final String CREDENTIAL = "taskLinkCredential";
    private static final Object LINK_A = new Object();
    private static final Object LINK_B = new Object();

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
        // #29 인터셉터 이후의 서버 속성만 대체한다. 실제 헤더나 문자 토큰은 사용하지 않는다.
        when(authorizer.authorizePreview()).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            Object credential = request.getAttribute(CREDENTIAL);
            if (credential == LINK_A) return 31L;
            if (credential == LINK_B) return 32L;
            throw new PreviewException(INVALID_LINK);
        });
        jdbc.update("UPDATE handovers SET status='ACTIVE'");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, handover_recipient_id, title, status, share_until)
                VALUES (1, 'rq_a', 1, '첫 업무', 'PENDING', '2027-01-24 15:00:00'),
                       (2, 'rq_b', 1, '둘째 업무', 'ACCEPTED', '2027-01-24 15:00:00')
                """);
        jdbc.update("""
                INSERT INTO task_access_tokens VALUES
                (31, 1, '2027-01-24 14:50:00', NULL), (32, 2, '2027-01-24 15:00:00', NULL)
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
        mvc.perform(get(PATH).requestAttr(CREDENTIAL, LINK_B)).andExpect(jsonPath("$.requestId").value("rq_b"));
        assertThat(jdbc.queryForList("SELECT * FROM handover_tasks ORDER BY id")).isEqualTo(before);
    }

    @Test
    void memberOrExternalIdsCannotReplaceTaskLink() throws Exception {
        error(get(PATH), 401, "INVALID_LINK");
        error(get(PATH).principal(() -> "member").param("tokenId", "31").param(CREDENTIAL, "31"),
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
        error(get(PATH), 429, "TOO_MANY_REQUESTS");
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
        return get(PATH).requestAttr(CREDENTIAL, LINK_A);
    }

    private void error(MockHttpServletRequestBuilder call, int statusCode, String code) throws Exception {
        var response = mvc.perform(call).andExpect(status().is(statusCode))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.traceId").isNotEmpty()).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("private-marker", "rq_a", "dummy-a");
    }
}
