package com.lifekit.backend.notification;

import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.notification.service.NotificationService;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsDeliveryFailed;
import com.lifekit.backend.sms.service.SmsMessageService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "spring.flyway.locations=classpath:db/migration",
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///sms_notification",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "lifekit.sms.retry-minutes=1"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/notification/sms-references.sql", "/db/migration/V12__create_task_access_tokens.sql",
        "/db/migration/V13__create_sms_messages.sql", "/db/migration/V15__create_notification_settings.sql",
        "/db/migration/V16__create_notifications.sql"
})
class SmsFailureNotificationTest {

    @Autowired SmsMessageService sms;
    @Autowired NotificationService notifications;
    @Autowired ApplicationEventPublisher events;
    @Autowired JdbcTemplate jdbc;
    @Autowired WebApplicationContext context;
    @MockitoBean Clock clock;

    private Instant start;
    private long id;

    @BeforeEach
    void prepare() {
        start = Instant.now();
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
        notifications.markRead(1, publicId);
        events.publishEvent(new SmsDeliveryFailed(id, 7));

        // 인증 주체만 대체하고 실제 NOTI-01 컨트롤러와 저장소를 사용한다.
        var jwt = Jwt.withTokenValue(UUID.randomUUID().toString()).header("typ", "JWT")
                .subject("u_owner").audience(List.of("life-kit-member")).build();
        var member = UsernamePasswordAuthenticationToken.authenticated(jwt, null, List.of());
        var response = MockMvcBuilders.webAppContextSetup(context).build()
                .perform(get("/api/v1/me/notifications").principal(member))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].notificationId").value(publicId))
                .andExpect(jsonPath("$.items[0].type").value("DELIVERY_FAILED"))
                .andExpect(jsonPath("$.items[0].handoverId").value("ho_test"))
                .andExpect(jsonPath("$.items[0].taskId").value("tk_test"))
                .andExpect(jsonPath("$.items[0].read").value(true))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("dummy-recipient", "eventKey", "tokenHash");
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
