package com.lifekit.backend.work.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.work.dto.WorkResponse.SharedField;
import com.lifekit.backend.work.repository.TaskWorkRepository.Snapshot;
import com.lifekit.backend.work.web.TaskWorkController;
import com.lifekit.backend.work.web.WorkExceptionHandler;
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
        "spring.datasource.url=jdbc:tc:mysql:8.4:///work_http",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Import(WorkAccessTestConfig.class)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {"/link/participants.sql", "/work/references.sql"})
class TaskWorkHttpTest {

    private static final String PATH = "/api/v1/guest/request/work";
    private static final String CREDENTIAL = "taskLinkCredential";
    private static final String AUTHORIZATION = "Authorization";
    private final String linkA = randomBearer();
    private final String linkB = randomBearer();


    @Autowired WebApplicationContext context;
    @Autowired HttpServletRequest request;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean WorkTokenResolver tokens;
    @MockitoBean SnapshotDecryptor decryptor;
    @MockitoBean Clock clock;
    private MockMvc mvc;

    @BeforeEach
    void prepare() {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        when(clock.instant()).thenReturn(Instant.parse("2027-01-24T14:00:00Z"));
        // 권한 대역은 두 가상 헤더만 구분하고 #29 인터셉터의 요청 속성은 건드리지 않는다.
        when(tokens.resolveTokenId()).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            String header = request.getHeader(AUTHORIZATION);
            if (linkA.equals(header)) return 31L;
            if (linkB.equals(header)) return 32L;
            throw new WorkException(WorkException.Code.INVALID_LINK);
        });
        when(decryptor.decrypt(any())).thenAnswer(call -> {
            Snapshot snapshot = call.getArgument(0);
            return new SharedField("항목-" + snapshot.uid(), "값-" + snapshot.uid());
        });
        jdbc.update("DELETE FROM test_reads");
        jdbc.update("DELETE FROM task_progress_logs");
        jdbc.update("DELETE FROM handover_task_fields");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("UPDATE handovers SET status='ACTIVE'");
        jdbc.update("UPDATE delegations SET status='ACTIVE'");
        jdbc.update("""
                INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
                VALUES (1, 'task_a', 1, 1, '첫 업무', 'ACCEPTED', '2027-01-24 15:00:00'),
                       (2, 'task_b', 1, 2, '둘째 업무', 'ACCEPTED', '2027-01-24 15:00:00')
                """);
        jdbc.update("""
                INSERT INTO task_access_tokens(id, handover_task_id, token_hash, created_at, expires_at) VALUES
                (31, 1, SHA2(UUID(),256), '2027-01-01', '2027-01-24 14:50:00'), (32, 2, SHA2(UUID(),256), '2027-01-01', '2027-01-24 15:00:00')
                """);
        jdbc.update("""
                INSERT INTO handover_task_fields(id, handover_task_id, life_entry_id, snapshot_uid, label_ciphertext, value_ciphertext) VALUES
                (1, 1, NULL, 'a', 'label-a', 'value-a'), (2, 2, 12, 'b', 'label-b', 'value-b')
                """);
        jdbc.update("""
                INSERT INTO task_progress_logs(id, handover_task_id, record_type, content, previous_status, changed_status, created_at) VALUES
                (1, 1, 'NOTE', '메모', 'ACCEPTED', 'IN_PROGRESS', '2027-01-24 13:00:00'), (2, 2, 'NOTE', '별도 기록', 'ACCEPTED', 'IN_PROGRESS', '2027-01-24 13:00:00')
                """);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACCEPTED", "IN_PROGRESS", "COMPLETED"})
    void returnsOnlyAssignedSnapshotsAndRecordsEachRead(String state) throws Exception {
        jdbc.update("UPDATE handover_tasks SET status=? WHERE id=1", state);
        var before = jdbc.queryForList("SELECT * FROM handover_tasks ORDER BY id");
        for (int i = 0; i < 2; i++) {
            mvc.perform(link().param("tokenId", "32").param("requestId", "task_b"))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(content().json("""
                            {"requestId":"task_a","title":"첫 업무","status":"%s",
                             "expiresAt":"2027-01-24T23:50:00+09:00",
                             "sharedInfo":[{"label":"항목-a","value":"값-a"}],
                             "records":[{"type":"NOTE","note":"메모","createdAt":"2027-01-24T22:00:00+09:00"}]}
                            """.formatted(state), JsonCompareMode.STRICT));
        }
        verify(tokens, times(2)).resolveTokenId();
        assertThat(jdbc.queryForList("SELECT token_id FROM test_reads", Long.class)).containsExactly(31L, 31L);
        mvc.perform(get(PATH).header(AUTHORIZATION, linkB))
                .andExpect(jsonPath("$.requestId").value("task_b"))
                .andExpect(jsonPath("$.sharedInfo[0].value").value("값-b"))
                .andExpect(jsonPath("$.records[0].note").value("별도 기록"));
        assertThat(jdbc.queryForList("SELECT * FROM handover_tasks ORDER BY id")).isEqualTo(before);
    }

    @Test
    void memberOrQueryParametersCannotReplaceCredential() throws Exception {
        error(get(PATH).header(AUTHORIZATION, randomBearer()), 401, "INVALID_LINK");
        error(get(PATH), 401, "INVALID_LINK");
        error(get(PATH).principal(() -> "member").param("tokenId", "31").param(CREDENTIAL, "31"),
                401, "INVALID_LINK");
        verifyNoInteractions(decryptor);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "REJECTED"})
    void deniesBeforeDecryption(String state) throws Exception {
        jdbc.update("UPDATE handover_tasks SET status=? WHERE id=1", state);
        error(link(), 403, "REQUEST_FORBIDDEN");
        verifyNoInteractions(decryptor);
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE handovers SET status='ENDED'", "UPDATE delegations SET status='REVOKED'",
            "UPDATE task_access_tokens SET revoked_at=NOW() WHERE id=31",
            "UPDATE handover_tasks SET access_revoked_at=NOW() WHERE id=1",
            "UPDATE handover_tasks SET share_until='2027-01-24 14:00:00' WHERE id=1"})
    void rechecksAccessAfterSuccessfulRead(String change) throws Exception {
        mvc.perform(link()).andExpect(status().isOk());
        jdbc.update(change);
        error(link(), 410, "ACCESS_ENDED");
        verify(decryptor, times(1)).decrypt(any());
    }

    @Test
    void refusesAtTokenExpiry() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2027-01-24T14:50:00Z"));
        error(link(), 410, "ACCESS_ENDED");
        verifyNoInteractions(decryptor);
    }

    @Test
    void hidesDecryptionFailure() throws Exception {
        doThrow(new IllegalStateException("private-marker")).when(decryptor).decrypt(any());
        error(link(), 500, "INTERNAL_ERROR");
    }

    @Test
    void discardsDecryptedResponseWhenRecordingFails() throws Exception {
        jdbc.execute("ALTER TABLE test_reads ADD CONSTRAINT fail_read CHECK (token_id <> 31)");
        try {
            error(link(), 500, "INTERNAL_ERROR");
            verify(decryptor).decrypt(any());
        } finally {
            jdbc.execute("ALTER TABLE test_reads DROP CHECK fail_read");
        }
    }

    @Test
    void missingResolverCannotBypassAuthentication() throws Exception {
        var factory = new DefaultListableBeanFactory();
        var work = mock(TaskWorkService.class);
        mvc = MockMvcBuilders.standaloneSetup(new TaskWorkController(
                factory.getBeanProvider(WorkTokenResolver.class), work))
                .setControllerAdvice(new WorkExceptionHandler()).build();
        error(link(), 500, "INTERNAL_ERROR");
        verifyNoInteractions(work);
    }

    private MockHttpServletRequestBuilder link() {
        return get(PATH).header(AUTHORIZATION, linkA);
    }

    private void error(MockHttpServletRequestBuilder call, int statusCode, String code) throws Exception {
        int before = reads();
        var response = mvc.perform(call).andExpect(status().is(statusCode))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andExpect(jsonPath("$.sharedInfo").doesNotExist())
                .andExpect(jsonPath("$.records").doesNotExist()).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("private-marker", "task_a", "value-a", "fail_read");
        assertThat(reads()).isEqualTo(before);
    }

    private int reads() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM test_reads", Integer.class);
    }

    // #29의 헤더 검사를 통과할 수 있는 일회용 값만 만들고 실제 토큰은 저장하지 않는다.
    private static String randomBearer() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return "Bearer " + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
