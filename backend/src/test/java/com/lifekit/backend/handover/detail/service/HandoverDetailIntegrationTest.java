package com.lifekit.backend.handover.detail.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.handover.detail.dto.HandoverDetailResponse.Status;
import com.lifekit.backend.handover.detail.dto.HandoverDetailResponse.Request;
import com.lifekit.backend.handover.detail.repository.HandoverDetailRepository;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@org.springframework.test.annotation.DirtiesContext
@SpringBootTest
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/handover-detail/participants.sql")
class HandoverDetailIntegrationTest {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///handover_detail");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired HandoverDetailService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired PlatformTransactionManager manager;

    @MockitoSpyBean HandoverDetailRepository repository;

    @BeforeEach
    void prepare() {
        jdbc.update("DELETE FROM task_progress_logs");
        jdbc.update("DELETE FROM sms_messages");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("DELETE FROM handover_recipients");
        jdbc.update("DELETE FROM handovers");
        jdbc.update("DELETE FROM delegations");
        jdbc.update("INSERT INTO delegations (id, owner_id, delegate_id, status, public_id, delegate_name, created_at, updated_at) VALUES (10, 1, 2, 'ACTIVE', 'dl_10', '대리인', NOW(), NOW())");
        jdbc.update("""
                INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, status, started_at, handover_type, situation) VALUES
                (1, 'ho_A', 1, 2, 10, 'ACTIVE', '2027-01-01 15:00:00', 'DELEGATE', 'EMERGENCY'),
                (2, 'ho_B', 3, 3, NULL, 'ACTIVE', '2027-01-02 15:00:00', 'SELF', 'EMERGENCY')
                """);
        jdbc.update("""
                INSERT INTO handover_recipients (id, handover_id, recipient_name, contact_id, recipient_phone_number) VALUES (1, 1, '담당A', 1, 'dummy-phone'), (2, 1, '담당B', 2, 'dummy-phone'), (3, 2, '담당C', 3, 'dummy-phone')
                """);
        jdbc.update("""
                INSERT INTO handover_tasks (id, handover_recipient_id, public_id, title, status, share_until, task_template_id) VALUES
                (12, 1, 'rq_b', '업무B', 'PENDING', '2027-01-03 15:00:00', 12),
                (11, 1, 'rq_a', '업무A', 'COMPLETED', '2027-01-02 15:00:00', 11),
                (13, 2, 'rq_c', '업무C', 'PENDING', '2027-01-04 15:00:00', 13),
                (14, 3, 'rq_d', '업무D', 'IN_PROGRESS', '2027-01-05 15:00:00', 14)
                """);
        jdbc.update("""
                INSERT INTO sms_messages (handover_task_id, message_type, recipient_phone_number, status)
                VALUES (11, 'TASK_REQUEST', 'dummy', 'SENT'), (12, 'TASK_REQUEST', 'dummy', 'FAILED'),
                (13, 'TASK_REQUEST', 'dummy', 'QUEUED'), (14, 'TASK_REQUEST', 'dummy', 'SENT'), (11, 'OTHER', 'dummy', 'FAILED')
                """);
        jdbc.update("""
                INSERT INTO task_progress_logs (id, handover_task_id, record_type, content, created_at, previous_status, changed_status) VALUES
                (3, 11, 'NOTE', '둘', '2027-01-01 16:00:00', 'IN_PROGRESS', 'IN_PROGRESS'),
                (2, 11, 'NOTE', '하나', '2027-01-01 16:00:00', 'IN_PROGRESS', 'IN_PROGRESS'),
                (1, 11, 'COMPLETE', NULL, '2027-01-01 17:00:00', 'IN_PROGRESS', 'COMPLETED'),
                (4, 14, 'NOTE', '다른 인계', '2027-01-02 16:00:00', 'IN_PROGRESS', 'IN_PROGRESS')
                """);
    }

    @Test
    void returnsOnlySpecifiedFieldsAndScopesRecordsToEachRequest() {
        var response = service.detail(2, "ho_A");
        assertThat(service.detail(1, "ho_A")).isEqualTo(response);
        assertThat(response.requests()).extracting(Request::requestId).containsExactly("rq_a", "rq_b", "rq_c");
        assertThat(response.requests()).extracting(Request::assigneeName).containsExactly("담당A", "담당A", "담당B");
        var body = json.readTree(json.writeValueAsString(response));
        assertThat(body.size()).isEqualTo(5);
        assertThat(body.get("handoverId").asString()).isEqualTo("ho_A");
        assertThat(body.get("ownerName").asString()).isEqualTo("소유자A");
        assertThat(body.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(body.get("startedAt").asString()).isEqualTo("2027-01-02T00:00:00+09:00");
        var requests = body.get("requests");
        assertThat(requests.get(0)).isEqualTo(json.readTree("""
                {"requestId":"rq_a","title":"업무A","assigneeName":"담당A","status":"COMPLETED",
                 "deliveryStatus":"SENT","expiresAt":"2027-01-03T00:00:00+09:00","records":[
                    {"type":"NOTE","note":"하나","createdAt":"2027-01-02T01:00:00+09:00"},
                    {"type":"NOTE","note":"둘","createdAt":"2027-01-02T01:00:00+09:00"},
                    {"type":"COMPLETE","createdAt":"2027-01-02T02:00:00+09:00"}]}
                """));
        assertThat(requests.get(1).get("records").isEmpty()).isTrue();
        assertThat(requests.get(1).get("expiresAt").asString()).isEqualTo("2027-01-04T00:00:00+09:00");
        assertThat(requests.get(1).get("deliveryStatus").asString()).isEqualTo("FAILED");
        assertThat(requests.get(2).get("deliveryStatus").asString()).isEqualTo("QUEUED");
        assertThat(body.toString()).doesNotContain("다른 인계", "담당C", "dummy");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "ACCEPTED", "IN_PROGRESS", "REJECTED", "COMPLETED", "EXPIRED", "REVOKED"})
    void deliveryRetryDoesNotRewriteTaskStatus(String state) {
        jdbc.update("UPDATE handover_tasks SET status=? WHERE id=12", state);
        var before = service.detail(1, "ho_A").requests().get(1);
        assertThat(before.status().name()).isEqualTo(state);
        assertThat(before.deliveryStatus().name()).isEqualTo("FAILED");
        jdbc.update("UPDATE sms_messages SET status='SENT' WHERE handover_task_id=12");
        var after = service.detail(1, "ho_A").requests().get(1);
        assertThat(after.status()).isEqualTo(before.status());
        assertThat(after.deliveryStatus().name()).isEqualTo("SENT");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE handovers SET status='ENDED' WHERE id=1",
            "UPDATE handovers SET initiated_by=1, delegation_id=NULL WHERE id=1",
            "UPDATE handovers SET initiated_by=4 WHERE id=1",
            "UPDATE delegations SET status='REVOKED'",
            "UPDATE delegations SET status='PENDING'",
            "UPDATE delegations SET delegate_id=4",
            "UPDATE delegations SET owner_id=4"
    })
    void blocksDelegateButPreservesOwnerHistory(String change) {
        var before = service.detail(2, "ho_A");
        jdbc.update(change);
        clearInvocations(repository);
        assertThatThrownBy(() -> service.detail(2, "ho_A")).hasMessage("FORBIDDEN");
        verify(repository, never()).findRequests(anyLong());
        assertThat(service.detail(1, "ho_A").requests()).isEqualTo(before.requests());
    }

    @Test
    void reconnectDoesNotRestorePreviousAccess() {
        jdbc.update("UPDATE delegations SET status='REVOKED'");
        jdbc.update("INSERT INTO delegations (id, owner_id, delegate_id, status, public_id, delegate_name, created_at, updated_at) VALUES (11, 1, 2, 'ACTIVE', 'dl_11', '대리인', NOW(), NOW())");
        assertThatThrownBy(() -> service.detail(2, "ho_A")).hasMessage("FORBIDDEN");
    }

    @Test
    void distinguishesMissingAndForbiddenAndSupportsDirectOwner() {
        assertThatThrownBy(() -> service.detail(4, "ho_A")).hasMessage("FORBIDDEN");
        assertThatThrownBy(() -> service.detail(1, "ho_a")).hasMessage("NOT_FOUND");
        assertThat(service.detail(3, "ho_B").requests()).extracting(Request::requestId).containsExactly("rq_d");
    }

    @Test
    void rejectsHandoverWithoutRequests() {
        jdbc.update("DELETE FROM sms_messages WHERE handover_task_id IN (11,12,13)");
        jdbc.update("DELETE FROM task_progress_logs WHERE handover_task_id IN (11,12,13)");
        jdbc.update("DELETE FROM handover_tasks WHERE handover_recipient_id IN (1,2)");
        assertThatThrownBy(() -> service.detail(1, "ho_A")).isInstanceOf(HandoverDetailException.class)
                .hasMessage("INTERNAL_ERROR").hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "DELETE FROM sms_messages WHERE handover_task_id=11 AND message_type='TASK_REQUEST'",
            "UPDATE handovers SET started_at=NULL WHERE id=1",
            "UPDATE handover_tasks SET title=REPEAT('x',51) WHERE id=11",
            "UPDATE task_progress_logs SET content=REPEAT('x',501) WHERE id=2"
    })
    void rejectsIncompleteDetailWithoutPartialResults(String change) {
        jdbc.update(change);
        assertThatThrownBy(() -> service.detail(1, "ho_A")).isInstanceOf(HandoverDetailException.class)
                .hasMessage("INTERNAL_ERROR").hasNoCause();
    }

    @Test
    void usesThreeSelectsForOneOrManyRequests() {
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            long before = selects();
            assertThat(service.detail(1, "ho_A").requests()).hasSize(3);
            assertThat(selects() - before).isEqualTo(3);
            before = selects();
            assertThat(service.detail(3, "ho_B").requests()).hasSize(1);
            assertThat(selects() - before).isEqualTo(3);
        });
    }

    private long selects() {
        return jdbc.queryForObject("SHOW SESSION STATUS LIKE 'Com_select'", (rs, row) -> rs.getLong(2));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ENDED", "REVOKED", "COMPLETED", "ACCEPTED", "REJECTED"})
    void usesOneSnapshotThenRefreshesOnNextRequest(String change) {
        // 권한 조회와 업무 조회 사이에 다른 연결이 커밋하도록 해 혼합된 응답을 검출한다.
        try (var writer = Executors.newSingleThreadExecutor()) {
            doAnswer(call -> {
                var update = writer.submit(() -> new TransactionTemplate(manager).executeWithoutResult(tx -> {
                    jdbc.update("UPDATE sms_messages SET status='SENT' WHERE handover_task_id=12");
                    if ("ENDED".equals(change)) {
                        jdbc.update("UPDATE handovers SET status='ENDED' WHERE id=1");
                    } else if ("REVOKED".equals(change)) {
                        jdbc.update("UPDATE delegations SET status='REVOKED'");
                    } else {
                        jdbc.update("UPDATE handover_tasks SET status=? WHERE id=12", change);
                        if ("COMPLETED".equals(change)) {
                            jdbc.update("INSERT INTO task_progress_logs (id, handover_task_id, record_type, content, created_at, previous_status, changed_status) VALUES (5,12,'COMPLETE',NULL,NOW(), 'IN_PROGRESS', 'COMPLETED')");
                        }
                    }
                }));
                update.get(10, TimeUnit.SECONDS);
                return call.callRealMethod();
            }).doCallRealMethod().when(repository).findRequests(1L);

            var first = service.detail(2, "ho_A");
            assertThat(first.status()).isEqualTo(Status.ACTIVE);
            var task = first.requests().get(1);
            assertThat(task.status().name()).isEqualTo("PENDING");
            assertThat(task.deliveryStatus().name()).isEqualTo("FAILED");
            assertThat(task.records()).isEmpty();
            if ("ENDED".equals(change) || "REVOKED".equals(change)) {
                assertThatThrownBy(() -> service.detail(2, "ho_A")).hasMessage("FORBIDDEN");
            } else {
                var latest = service.detail(2, "ho_A").requests().get(1);
                assertThat(latest.status().name()).isEqualTo(change);
                assertThat(latest.deliveryStatus().name()).isEqualTo("SENT");
                assertThat(latest.records()).hasSize("COMPLETED".equals(change) ? 1 : 0);
            }
        }
    }
}
