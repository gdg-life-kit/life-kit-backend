package com.lifekit.backend.accesslog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.accesslog.entity.AccessLog;
import com.lifekit.backend.accesslog.service.AccessLogService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import com.lifekit.backend.work.dto.WorkResponse.SharedField;
import com.lifekit.backend.work.repository.TaskWorkRepository.Snapshot;
import com.lifekit.backend.work.service.SnapshotDecryptor;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "spring.flyway.locations=classpath:db/migration",
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///work_access",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/accesslog/work.sql", "/db/migration/V12__create_task_access_tokens.sql", "/db/migration/V17__create_access_logs.sql"})
class WorkAccessIntegrationTest {

    private static final String PATH = "/api/v1/guest/request/work";
    @Autowired TaskAccessTokenService tokens;
    @Autowired AccessLogService logs;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean SnapshotDecryptor decryptor;
    private MockMvc mvc;
    private IssuedToken first;
    private LocalDateTime deadline;

    @BeforeEach
    void prepare(@Autowired WebApplicationContext context) {
        // #14 보안 필터는 별도 통합한다. 여기서는 #29 인터셉터부터 #54 HTTP 응답까지 실행한다.
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        jdbc.update("DELETE FROM access_logs");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("UPDATE delegations SET status='ACTIVE'");
        jdbc.update("UPDATE handovers SET status='ACTIVE'");
        deadline = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).truncatedTo(ChronoUnit.MICROS);
        for (long id = 1; id <= 2; id++) {
            jdbc.update("INSERT INTO handover_tasks VALUES (?, ?, 1, '업무', 'PENDING', ?, NULL)",
                    id, "rq_" + id, deadline);
        }
        first = tokens.issue(1, deadline);
    }

    private MockHttpServletRequestBuilder read(IssuedToken token) {
        return get(PATH).header("Authorization", "Bearer " + token.forDelivery());
    }

    private void denied(MockHttpServletRequestBuilder request, int statusCode, String code) throws Exception {
        var response = mvc.perform(request).andExpect(status().is(statusCode))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("sharedInfo", "record-a", "cipher-value",
                "private-marker", "access_token_id", "access_logs", "tokenHash");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACCEPTED", "IN_PROGRESS", "COMPLETED"})
    void onlyReadsAndLogsTheAuthenticatedTaskEveryTime(String state) throws Exception {
        var other = tokens.issue(2, deadline);
        long otherId = tokens.resolve(other.forDelivery()).tokenId();
        long expectedId = tokens.resolve(first.forDelivery()).tokenId();
        jdbc.update("UPDATE handover_tasks SET status=?", state);
        when(decryptor.decrypt(any())).thenAnswer(call -> {
            var snapshot = call.getArgument(0, Snapshot.class);
            assertThat(snapshot.valueCiphertext()).isEqualTo("cipher-value");
            return new SharedField("항목", "private-marker");
        });
        for (int i = 0; i < 2; i++) {
            var response = mvc.perform(read(first).param("taskId", "2").param("tokenId", Long.toString(otherId)))
                    .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.requestId").value("rq_1"))
                    .andExpect(jsonPath("$.status").value(state))
                    .andExpect(jsonPath("$.sharedInfo.length()").value(1))
                    .andExpect(jsonPath("$.sharedInfo[0].value").value("private-marker"))
                    .andExpect(jsonPath("$.records.length()").value(1))
                    .andExpect(jsonPath("$.records[0].note").value("record-a")).andReturn().getResponse();
            assertThat(response.getContentAsString()).doesNotContain("cipher-value", "tokenId", "record-b");
        }
        assertThat(logs.history(1)).hasSize(2).allSatisfy(log -> {
            assertThat(log.isSuccess()).isTrue();
            assertThat(log.getAccessTokenId()).isEqualTo(expectedId);
        });
        assertThat(logs.history(2)).isEmpty();
    }

    @Test
    void unidentifiedRequestsNeverCreateHistory() throws Exception {
        denied(get(PATH), 401, "INVALID_LINK");
        jdbc.update("DELETE FROM task_access_tokens");
        denied(read(first), 401, "INVALID_LINK");
        assertThat(logs.history(1)).isEmpty();
        verifyNoInteractions(decryptor);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "REJECTED"})
    void recordsForbiddenReadWithoutDecrypting(String state) throws Exception {
        jdbc.update("UPDATE handover_tasks SET status=? WHERE id=1", state);
        denied(read(first), 403, "REQUEST_FORBIDDEN");
        assertThat(logs.history(1)).extracting(AccessLog::isSuccess).containsExactly(false);
        verifyNoInteractions(decryptor);
    }

    @ParameterizedTest
    @ValueSource(strings = {"TOKEN", "TOKEN_EXPIRY", "DEADLINE", "TASK", "HANDOVER", "DELEGATION"})
    void recordsIdentifiableDenialAfterAccessEnds(String reason) throws Exception {
        jdbc.update("UPDATE handover_tasks SET status='ACCEPTED' WHERE id=1");
        switch (reason) {
            case "TOKEN" -> tokens.revokeForTasks(Set.of(1L));
            case "TOKEN_EXPIRY" -> jdbc.update("""
                    UPDATE task_access_tokens SET created_at=UTC_TIMESTAMP(6) - INTERVAL 1 DAY,
                        expires_at=UTC_TIMESTAMP(6) WHERE handover_task_id=1
                    """);
            case "DEADLINE" -> jdbc.update("UPDATE handover_tasks SET share_until=UTC_TIMESTAMP(6) WHERE id=1");
            case "TASK" -> jdbc.update("UPDATE handover_tasks SET access_revoked_at=UTC_TIMESTAMP(6) WHERE id=1");
            case "HANDOVER" -> jdbc.update("UPDATE handovers SET status='ENDED'");
            case "DELEGATION" -> jdbc.update("UPDATE delegations SET status='REVOKED'");
            default -> throw new AssertionError();
        }
        denied(read(first), 410, "ACCESS_ENDED");
        assertThat(logs.history(1)).extracting(AccessLog::isSuccess).containsExactly(false);
        verifyNoInteractions(decryptor);
    }

    @Test
    void decryptionFailureIsRecordedWithoutReturningDetails() throws Exception {
        jdbc.update("UPDATE handover_tasks SET status='ACCEPTED' WHERE id=1");
        when(decryptor.decrypt(any())).thenThrow(new IllegalStateException("private-marker"));
        denied(read(first), 500, "INTERNAL_ERROR");
        assertThat(logs.history(1)).extracting(AccessLog::isSuccess).containsExactly(false);
    }

    @Test
    void logInsertFailureSuppressesTheDecryptedResponse() throws Exception {
        jdbc.update("UPDATE handover_tasks SET status='ACCEPTED' WHERE id=1");
        when(decryptor.decrypt(any())).thenReturn(new SharedField("항목", "private-marker"));
        jdbc.execute("ALTER TABLE access_logs ADD CONSTRAINT refuse_success CHECK (success = FALSE)");
        try {
            denied(read(first), 500, "INTERNAL_ERROR");
        } finally {
            jdbc.execute("ALTER TABLE access_logs DROP CHECK refuse_success");
        }
        verify(decryptor).decrypt(any());
        assertThat(logs.history(1)).isEmpty();
    }
}
