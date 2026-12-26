package com.lifekit.backend.notification;

import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.notification.service.NotificationService;
import com.lifekit.backend.sms.scheduler.SmsConfirmationScheduler;
import com.lifekit.backend.sms.scheduler.SmsDispatchScheduler;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsDeliveryFailed;
import com.lifekit.backend.sms.service.SmsMessageService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

@DirtiesContext
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///sms_notification",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "lifekit.sms.retry-minutes=1"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("local")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/notification/sms-references.sql")
class SmsFailureNotificationTest {

    @Autowired SmsMessageService sms;
    @Autowired NotificationService notifications;
    @Autowired ApplicationEventPublisher events;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired PasswordEncoder encoder;
    @MockitoBean Clock clock;

    private Instant start;
    private long id;

    @BeforeEach
    void prepare() {
        start = Instant.now();
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(start);
        jdbc.update("DELETE FROM notifications");
        jdbc.update("DELETE FROM notification_settings");
        jdbc.update("DELETE FROM sms_messages");
        jdbc.update("DELETE FROM task_access_tokens");
        id = sms.enqueue(7, "dummy-recipient");
    }

    @Test
    void permanentFailureAppearsOnceInOwnerInboxAndReplayPreservesReadState() throws Exception {
        assertThat(sms.dispatch(id, (attempt, task, phone, token) -> new SmsSender.Rejected(PERMANENT))).isTrue();
        var items = notifications.inbox(1).items();
        assertThat(items).hasSize(1);
        assertThat(notifications.inbox(2).items()).isEmpty();
        var publicId = items.getFirst().notificationId();
        // 발송 결과만 모의 처리하고 로그인부터 세션 회수까지 실제 회원 인증 필터를 통과한다.
        String password = UUID.randomUUID() + "Aa1!";
        String phone = "01000000281";
        jdbc.update("UPDATE users SET phone_number=?, password_hash=? WHERE id=1", phone, encoder.encode(password));
        String login = mvc.perform(post("/api/v1/auth/login").contentType("application/json").content("""
                        {"phone":"%s","password":"%s"}
                        """.formatted(phone, password)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String bearer = "Bearer " + JsonPath.<String>read(login, "$.accessToken");
        String inbox = "/api/v1/me/notifications";
        mvc.perform(put(inbox + "/{id}/read", publicId).header("Authorization", bearer))
                .andExpect(status().isNoContent());
        events.publishEvent(new SmsDeliveryFailed(id, 7));

        var response = mvc.perform(get(inbox).header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].notificationId").value(publicId))
                .andExpect(jsonPath("$.items[0].type").value("DELIVERY_FAILED"))
                .andExpect(jsonPath("$.items[0].handoverId").value("ho_test"))
                .andExpect(jsonPath("$.items[0].taskId").value("tk_test"))
                .andExpect(jsonPath("$.items[0].read").value(true))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("dummy-recipient", "eventKey", "tokenHash");
        mvc.perform(delete("/api/v1/auth/session").header("Authorization", bearer))
                .andExpect(status().isNoContent());
        mvc.perform(get(inbox).header("Authorization", bearer)).andExpect(status().isUnauthorized());
    }

    @Test
    void temporaryFailureNotifiesOnlyAfterLastRetry() {
        SmsSender temporary = (attempt, task, phone, token) -> new SmsSender.Rejected(TEMPORARY);
        assertThat(sms.dispatch(id, temporary)).isTrue();
        assertThat(notifications.inbox(1).items()).isEmpty();
        when(clock.instant()).thenReturn(start.plusSeconds(60));
        assertThat(sms.dispatch(id, temporary)).isTrue();
        assertThat(notifications.inbox(1).items()).hasSize(1);
    }

    @Test
    void schedulersNotifyOnlyOnceAfterUnknownReceiptBecomesPermanentFailure() {
        // 외부 제공자와 타이머만 대체하고, 대상 조회부터 최종 실패 이벤트 처리까지 실행한다.
        var sent = new ArrayList<SmsSender.Attempt>();
        var checked = new ArrayList<SmsSender.Attempt>();
        var dispatch = new SmsDispatchScheduler(sms, (attempt, task, phone, token) -> {
            sent.add(attempt);
            return new SmsSender.Rejected(UNKNOWN);
        }, 10);
        var confirmation = new SmsConfirmationScheduler(sms, attempt -> {
            checked.add(attempt);
            return new SmsSender.Rejected(PERMANENT);
        }, 10);

        dispatch.dispatchDue();
        when(clock.instant()).thenReturn(start.plusSeconds(300));
        dispatch.dispatchDue();
        assertThat(sent).containsExactly(new SmsSender.Attempt(id, 1));
        assertThat(activeTokens()).isOne();
        assertThat(notifications.inbox(1).items()).isEmpty();

        confirmation.confirmPending();
        confirmation.confirmPending();
        dispatch.dispatchDue();
        assertThat(checked).containsExactlyElementsOf(sent);
        assertThat(sent).hasSize(1);
        assertThat(activeTokens()).isZero();
        assertThat(notifications.inbox(1).items()).hasSize(1);
        assertThat(notifications.inbox(2).items()).isEmpty();
    }

    @Test
    void unknownReceiptThenSuccessDoesNotNotify() {
        assertThat(sms.dispatch(id, (attempt, task, phone, token) -> new SmsSender.Rejected(UNKNOWN))).isTrue();
        assertThat(notifications.inbox(1).items()).isEmpty();
        assertThat(sms.confirm(new SmsSender.Attempt(id, 1), key -> new SmsSender.Accepted(key.providerKey()))).isTrue();
        assertThat(notifications.inbox(1).items()).isEmpty();
    }

    @Test
    void disabledNotificationsStillAllowFailureAndTokenRevocation() {
        jdbc.update("INSERT INTO notification_settings (user_id, handover_enabled) VALUES (1, FALSE)");
        assertThat(sms.dispatch(id, (attempt, task, phone, token) -> new SmsSender.Rejected(PERMANENT))).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM sms_messages", String.class)).isEqualTo("FAILED");
        assertThat(activeTokens()).isZero();
        assertThat(notifications.inbox(1).items()).isEmpty();
    }

    @Test
    void failedNotificationRollsBackConfirmationAndTokenRevocationUntilNextLookup() {
        assertThat(sms.dispatch(id, (attempt, task, phone, token) -> new SmsSender.Rejected(UNKNOWN))).isTrue();
        var attempt = new SmsSender.Attempt(id, 1);
        var rejected = new SmsSender.Rejected(PERMANENT);
        jdbc.execute("ALTER TABLE notifications ADD CONSTRAINT reject_sms CHECK (notification_type <> 'DELIVERY_FAILED')");
        try {
            assertThatThrownBy(() -> sms.confirm(attempt, key -> rejected))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
        } finally {
            jdbc.execute("ALTER TABLE notifications DROP CHECK reject_sms");
        }
        assertThat(jdbc.queryForObject("SELECT failure_code FROM sms_messages", String.class)).isEqualTo("UNKNOWN");
        assertThat(activeTokens()).isOne();
        assertThat(notifications.inbox(1).items()).isEmpty();

        // 접수 조회 선점은 별도로 커밋되므로 다음 조회 시각까지 기다린다.
        when(clock.instant()).thenReturn(start.plusSeconds(300));
        assertThat(sms.confirm(attempt, key -> rejected)).isTrue();
        assertThat(activeTokens()).isZero();
        assertThat(notifications.inbox(1).items()).hasSize(1);
    }

    private int activeTokens() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM task_access_tokens WHERE revoked_at IS NULL", Integer.class);
    }
}
