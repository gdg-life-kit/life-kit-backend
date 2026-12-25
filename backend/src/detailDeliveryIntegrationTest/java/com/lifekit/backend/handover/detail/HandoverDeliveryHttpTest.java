package com.lifekit.backend.handover.detail;

import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.expiry.scheduler.ShareExpiryProcessor;
import com.lifekit.backend.expiry.service.ShareExpiryService;
import com.lifekit.backend.handover.end.service.EndSmsStopper;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsMessageService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///detail_delivery",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "lifekit.sms.retry-minutes=1"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/handover-detail/references.sql", "/db/migration/V12__create_task_access_tokens.sql",
        "/db/migration/V13__create_sms_messages.sql", "/db/migration/V15__create_notification_settings.sql"})
// #27 최종 실패 알림이 참조하는 원본 업무를 알림 테이블의 외래 키보다 먼저 준비한다.
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        "CREATE TABLE task_templates (id BIGINT PRIMARY KEY)",
        "INSERT INTO task_templates (id) VALUES (101), (102)",
        "ALTER TABLE handover_tasks ADD task_template_id BIGINT NOT NULL",
        "ALTER TABLE handover_recipients ADD recipient_phone_number VARCHAR(20)",
        "ALTER TABLE handover_tasks ADD access_revoked_at DATETIME(6), ADD updated_at DATETIME(6), ADD version BIGINT DEFAULT 0"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/db/migration/V16__create_notifications.sql")
class HandoverDeliveryHttpTest {

    @Autowired SmsMessageService sms;
    @Autowired ShareExpiryProcessor processor;
    @Autowired ShareExpiryService expiry;
    @Autowired EndSmsStopper stopper;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean Clock clock;

    private MockMvc mvc;
    private Instant start;
    private long first;
    private long second;
    private static final SmsSender ACCEPT = (attempt, task, phone, token) -> new SmsSender.Accepted("provider-marker");
    private static final SmsSender RETRY = (attempt, task, phone, token) -> new SmsSender.Rejected(TEMPORARY);

    @BeforeEach
    void prepare(@Autowired WebApplicationContext context) {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        start = Instant.now();
        when(clock.instant()).thenReturn(start);
        jdbc.update("DELETE FROM notifications");
        jdbc.update("DELETE FROM sms_messages");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("DELETE FROM handover_recipients");
        jdbc.update("DELETE FROM handovers");
        jdbc.update("DELETE FROM delegations");
        jdbc.update("INSERT INTO delegations VALUES (10, 1, 2, 'ACTIVE')");
        jdbc.update("INSERT INTO handovers VALUES (1, 'ho_A', 1, 2, 10, 'ACTIVE', UTC_TIMESTAMP(6))");
        jdbc.update("INSERT INTO handover_recipients VALUES (1, 1, '담당A', 'dummy-phone')");
        jdbc.update("""
                INSERT INTO handover_tasks
                    (id, handover_recipient_id, task_template_id, public_id, title, status, share_until) VALUES
                (11, 1, 101, 'rq_a', '업무A', 'PENDING', UTC_TIMESTAMP(6) + INTERVAL 1 DAY),
                (12, 1, 102, 'rq_b', '업무B', 'PENDING', UTC_TIMESTAMP(6) + INTERVAL 1 DAY)
                """);
        first = sms.enqueue(11, "dummy-phone");
        second = sms.enqueue(12, "dummy-phone");
    }

    private MockHttpServletRequestBuilder detail(String subject) {
        // 보안 필터가 검증한 회원 주체만 대체한다. 회원과 인계 접근 권한은 실제 DB로 확인한다.
        var jwt = Jwt.withTokenValue(UUID.randomUUID().toString()).header("typ", "JWT")
                .subject(subject).audience(List.of("life-kit-member")).build();
        return get("/api/v1/handovers/ho_A")
                .principal(UsernamePasswordAuthenticationToken.authenticated(jwt, null, List.of()));
    }

    private void expect(String subject, String task, String delivery, String otherDelivery) throws Exception {
        var response = mvc.perform(detail(subject)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.requests.length()").value(2))
                .andExpect(jsonPath("$.requests[0].requestId").value("rq_a"))
                .andExpect(jsonPath("$.requests[0].status").value(task))
                .andExpect(jsonPath("$.requests[0].deliveryStatus").value(delivery))
                .andExpect(jsonPath("$.requests[1].requestId").value("rq_b"))
                .andExpect(jsonPath("$.requests[1].status").value("PENDING"))
                .andExpect(jsonPath("$.requests[1].deliveryStatus").value(otherDelivery))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("provider-marker", "dummy-phone",
                "accessTokenId", "failureCode", "stopReason", "retryCount", "tokenHash");
    }

    @Test
    void sameRecipientHasIndependentDeliveryResults() throws Exception {
        expect("user_a", "PENDING", "QUEUED", "QUEUED");
        assertThat(sms.dispatch(second, ACCEPT)).isTrue();
        assertThat(sms.dispatch(first, (attempt, task, phone, token) -> new SmsSender.Rejected(PERMANENT))).isTrue();
        expect("user_a", "PENDING", "FAILED", "SENT");
        expect("user_b", "PENDING", "FAILED", "SENT");
        mvc.perform(detail("user_c")).andExpect(status().isForbidden());
    }

    @Test
    void temporaryFailuresRemainQueuedUntilSuccessOrExhaustion() throws Exception {
        sms.dispatch(first, RETRY);
        sms.dispatch(second, RETRY);
        expect("user_b", "PENDING", "QUEUED", "QUEUED");
        when(clock.instant()).thenReturn(start.plusSeconds(60));
        assertThat(sms.dispatch(first, ACCEPT)).isTrue();
        assertThat(sms.dispatch(second, RETRY)).isTrue();
        expect("user_a", "PENDING", "SENT", "FAILED");
    }

    @Test
    void unknownReceiptRemainsQueuedUntilConfirmed() throws Exception {
        sms.dispatch(first, (attempt, task, phone, token) -> { throw new IllegalStateException(); });
        expect("user_a", "PENDING", "QUEUED", "QUEUED");
        var attempt = new SmsSender.Attempt(first, 1);
        assertThat(sms.confirm(attempt, ignored -> new SmsSender.Rejected(UNKNOWN))).isFalse();
        expect("user_a", "PENDING", "QUEUED", "QUEUED");
        when(clock.instant()).thenReturn(start.plusSeconds(300));
        assertThat(sms.confirm(attempt, ignored -> new SmsSender.Accepted("provider-marker"))).isTrue();
        expect("user_a", "PENDING", "SENT", "QUEUED");
    }

    @Test
    void expiryStopsPendingRetryButPreservesSentHistory() throws Exception {
        sms.dispatch(first, RETRY);
        sms.dispatch(second, ACCEPT);
        jdbc.update("UPDATE handover_tasks SET share_until=UTC_TIMESTAMP(6) WHERE id=11");
        processor.expireTasks(expiry.currentPolicy());
        expect("user_a", "EXPIRED", "FAILED", "SENT");
        jdbc.update("UPDATE handover_tasks SET share_until=UTC_TIMESTAMP(6) WHERE id=12");
        processor.expireTasks(expiry.currentPolicy());
        mvc.perform(detail("user_b")).andExpect(status().isOk())
                .andExpect(jsonPath("$.requests[1].status").value("EXPIRED"))
                .andExpect(jsonPath("$.requests[1].deliveryStatus").value("SENT"));
    }

    @Test
    void ownerSeesStoppedReservationsAfterEndButDelegateCannotRead() throws Exception {
        sms.dispatch(first, ACCEPT);
        new TransactionTemplate(manager).executeWithoutResult(tx -> {
            // #60의 인계 상태 전이만 재현하고 예약 중단은 #32에 위임한다.
            jdbc.update("UPDATE handovers SET status='ENDED'");
            jdbc.update("UPDATE handover_tasks SET status='REVOKED', access_revoked_at=UTC_TIMESTAMP(6)");
            stopper.stopPending(1, LocalDateTime.ofInstant(start, ZoneOffset.UTC));
        });
        mvc.perform(detail("user_b")).andExpect(status().isForbidden());
        mvc.perform(detail("user_a")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ENDED"))
                .andExpect(jsonPath("$.requests[0].status").value("REVOKED"))
                .andExpect(jsonPath("$.requests[0].deliveryStatus").value("SENT"))
                .andExpect(jsonPath("$.requests[1].deliveryStatus").value("FAILED"));
    }
}
