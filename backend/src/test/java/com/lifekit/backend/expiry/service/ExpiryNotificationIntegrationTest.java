package com.lifekit.backend.expiry.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.expiry.scheduler.ShareExpiryScheduler;
import com.lifekit.backend.notification.event.NotificationEvent;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

@DirtiesContext
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///expiry_notifications",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "lifekit.expiry.enabled=true", "lifekit.expiry.batch-size=1",
        "lifekit.expiry.expire-cron=-", "lifekit.expiry.reminder-cron=-"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(ExpiryNotificationIntegrationTest.FixedTime.class)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/expiry/references.sql")
@Sql(statements = {"DELETE FROM notifications", "DELETE FROM notification_settings",
        "DELETE FROM task_share_settings", "DELETE FROM task_templates"})
class ExpiryNotificationIntegrationTest {

    private static final String ROOT = "/api/v1/me/notifications";
    private static final LocalDateTime NOW = LocalDateTime.of(2027, 1, 24, 0, 0);
    private static final LocalDateTime TODAY_END = NOW.plusHours(15);

    // 한국 시간 오전 9시 기준으로 스케줄러와 이벤트 처리기의 날짜 판정을 맞춘다.
    @TestConfiguration(proxyBeanMethods = false)
    static class FixedTime {
        @Bean
        @Primary // 회원 인증용 verificationClock과 함께 실행해도 만료 판정은 고정 시각을 사용한다.
        Clock clock() {
            return Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        }

        @Bean
        @Primary
        ShareExpiryService expiryAtNine(Clock clock) {
            return new ShareExpiryService(clock, 7);
        }
    }

    @Autowired ShareExpiryScheduler scheduler;
    @Autowired ApplicationEventPublisher events;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @Autowired MockMvc mvc;
    @Autowired PasswordEncoder encoder;

    // 로그인 제한이 다른 시나리오의 요청에 영향을 받지 않도록 테스트용 번호를 분리한다.
    private static final AtomicInteger PHONE_SEQUENCE = new AtomicInteger(4200);

    private String ownerBearer;
    private String otherBearer;

    @BeforeEach
    void prepare() throws Exception {
        // 기한 판정만 고정하고 회원 인증은 실제 로그인 API와 보안 필터를 거친다.
        ownerBearer = login(1);
        otherBearer = login(2);
    }

    private String login(long userId) throws Exception {
        String phone = "0100000" + PHONE_SEQUENCE.getAndIncrement();
        String password = UUID.randomUUID() + "Aa1!";
        jdbc.update("UPDATE users SET phone_number=?, password_hash=? WHERE id=?",
                phone, encoder.encode(password), userId);
        var response = mvc.perform(post("/api/v1/auth/login").contentType("application/json").content("""
                        {"phone":"%s","password":"%s"}
                        """.formatted(phone, password)))
                .andExpect(status().isOk()).andReturn().getResponse();
        return "Bearer " + json.readTree(response.getContentAsByteArray()).get("accessToken").asString();
    }

    private void task(long id, long owner, LocalDateTime deadline) {
        jdbc.update("""
                INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title)
                VALUES (?, ?, ?, ?, 'HOME', '업무')
                """, id, "tk_" + id, owner, owner);
        jdbc.update("INSERT INTO task_share_settings (id, task_template_id, share_until) VALUES (?, ?, ?)",
                id + 100, id, deadline);
    }

    private LocalDateTime notified(long id) {
        return jdbc.queryForObject("SELECT expiry_notified_at FROM task_share_settings WHERE task_template_id=?",
                LocalDateTime.class, id);
    }

    private ResultActions inbox(String bearer, int size) throws Exception {
        return mvc.perform(get(ROOT).header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items.length()").value(size));
    }

    private String onlyId() throws Exception {
        var response = inbox(ownerBearer, 1).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).get("items").get(0).get("notificationId").asString();
    }

    @Test
    void ownerSeesOnlyEligibleTasksAndCanOptBackIn() throws Exception {
        task(31, 1, TODAY_END.plusDays(7));
        task(32, 1, TODAY_END.plusDays(8));
        task(33, 1, NOW);
        task(34, 1, null);
        task(35, 1, TODAY_END);
        task(36, 2, TODAY_END);
        jdbc.update("UPDATE task_templates SET deleted_at=? WHERE id=35", NOW);
        jdbc.update("INSERT INTO notification_settings (user_id, handover_enabled, expiry_enabled) VALUES (2, FALSE, FALSE)");

        scheduler.notifyOwners();
        var response = inbox(ownerBearer, 1)
                .andExpect(jsonPath("$.items[0].taskId").value("tk_31"))
                .andExpect(jsonPath("$.items[0].type").value("EXPIRING_SOON"))
                .andExpect(jsonPath("$.items[0].title").value("공유 기한 만료 예정"))
                .andExpect(jsonPath("$.items[0].message").value("업무 공유 종료까지 7일 남았습니다."))
                .andExpect(jsonPath("$.items[0].read").value(false)).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("userId", "eventKey", "dummy", "handoverId");
        assertThat(notified(31)).isEqualTo(NOW);
        inbox(otherBearer, 0);
        assertThat(notified(36)).isNull();

        jdbc.update("UPDATE notification_settings SET expiry_enabled=TRUE WHERE user_id=2");
        scheduler.notifyOwners();
        inbox(otherBearer, 1).andExpect(jsonPath("$.items[0].taskId").value("tk_36"))
                .andExpect(jsonPath("$.items[0].message").value("오늘 업무 공유가 종료됩니다."));
        assertThat(notified(36)).isEqualTo(NOW);
    }

    @Test
    void eventAndSchedulerShareOneNotificationAndPreserveReadState() throws Exception {
        task(31, 1, TODAY_END);
        events.publishEvent(new NotificationEvent.ExpiringSoon(31, TODAY_END));
        String id = onlyId();
        mvc.perform(put(ROOT + "/{id}/read", id).header("Authorization", otherBearer)).andExpect(status().isNotFound());
        mvc.perform(put(ROOT + "/{id}/read", id).header("Authorization", ownerBearer)).andExpect(status().isNoContent());

        scheduler.notifyOwners();
        scheduler.notifyOwners();
        assertThat(notified(31)).isEqualTo(NOW);
        inbox(ownerBearer, 1).andExpect(jsonPath("$.items[0].notificationId").value(id))
                .andExpect(jsonPath("$.items[0].read").value(true));
    }

    @Test
    void revokedSessionCannotReadOrMarkAnExpiryReminder() throws Exception {
        task(31, 1, TODAY_END);
        scheduler.notifyOwners();
        String id = onlyId();

        mvc.perform(delete("/api/v1/auth/session").header("Authorization", ownerBearer))
                .andExpect(status().isNoContent());
        mvc.perform(get(ROOT).header("Authorization", ownerBearer)).andExpect(status().isUnauthorized());
        mvc.perform(put(ROOT + "/{id}/read", id).header("Authorization", ownerBearer))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT is_read FROM notifications WHERE public_id=?",
                Boolean.class, id)).isFalse();
    }

    @Test
    void resettingMarkerOnlyCreatesAnotherNotificationForANewDeadline() throws Exception {
        task(31, 1, TODAY_END);
        scheduler.notifyOwners();
        String id = onlyId();
        jdbc.update("UPDATE task_share_settings SET expiry_notified_at=NULL");
        scheduler.notifyOwners();
        assertThat(onlyId()).isEqualTo(id);

        // #31의 기한 변경을 재현한다. 과거 알림은 보존하고 새 기한만 추가한다.
        jdbc.update("UPDATE task_share_settings SET share_until=?, expiry_notified_at=NULL", TODAY_END.plusDays(2));
        scheduler.notifyOwners();
        scheduler.notifyOwners();
        inbox(ownerBearer, 2).andExpect(jsonPath("$.items[0].message").value("업무 공유 종료까지 2일 남았습니다."))
                .andExpect(jsonPath("$.items[1].notificationId").value(id));
    }

    @Test
    void markerFailureRollsBackOnlyThatNotificationAndNextRunRetries() throws Exception {
        task(31, 1, TODAY_END);
        task(32, 1, TODAY_END);
        jdbc.execute("ALTER TABLE task_share_settings ADD CONSTRAINT reject_marker "
                + "CHECK (task_template_id <> 31 OR expiry_notified_at IS NULL)");
        try {
            scheduler.notifyOwners();
            assertThat(notified(31)).isNull();
            assertThat(notified(32)).isEqualTo(NOW);
            inbox(ownerBearer, 1).andExpect(jsonPath("$.items[0].taskId").value("tk_32"));
        } finally {
            jdbc.execute("ALTER TABLE task_share_settings DROP CHECK reject_marker");
        }
        scheduler.notifyOwners();
        assertThat(notified(31)).isEqualTo(NOW);
        inbox(ownerBearer, 2);
    }

    @Test
    void concurrentRunsCommitOnce() throws Exception {
        task(31, 1, TODAY_END);
        var gate = new CyclicBarrier(2);
        Callable<Void> run = () -> {
            gate.await(10, TimeUnit.SECONDS);
            scheduler.notifyOwners();
            return null;
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (var job : pool.invokeAll(List.of(run, run), 30, TimeUnit.SECONDS)) {
                job.get();
            }
        }
        assertThat(notified(31)).isEqualTo(NOW);
        inbox(ownerBearer, 1);
    }
}
