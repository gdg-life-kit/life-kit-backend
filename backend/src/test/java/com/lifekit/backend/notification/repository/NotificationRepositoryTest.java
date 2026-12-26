package com.lifekit.backend.notification.repository;

import static com.lifekit.backend.notification.entity.NotificationType.*;
import static org.assertj.core.api.Assertions.*;

import com.lifekit.backend.notification.NotificationTestCleanup;
import com.lifekit.backend.notification.dto.Notifications;
import com.lifekit.backend.notification.entity.Notification;
import com.lifekit.backend.notification.service.NotificationService;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@Transactional
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        "CREATE TABLE delegations (id BIGINT PRIMARY KEY, public_id VARCHAR(64) NOT NULL)",
        "CREATE TABLE handovers (id BIGINT PRIMARY KEY, public_id VARCHAR(64) NOT NULL)",
        "CREATE TABLE task_templates (id BIGINT PRIMARY KEY, public_id VARCHAR(64) NOT NULL)"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "file:db/pending/create_notifications.sql")
@Sql(statements = {
        """
        INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
        VALUES (1, 'u_a', '회원A', 'dummy-a', 'GENERAL', NOW(), NOW()),
               (2, 'u_b', '회원B', 'dummy-b', 'GENERAL', NOW(), NOW());
        """,
        "INSERT INTO delegations VALUES (3, 'dl_example')",
        "INSERT INTO handovers VALUES (4, 'ho_example')",
        "INSERT INTO task_templates VALUES (5, 'tk_example')"
})
class NotificationRepositoryTest {

    // V1 회원 테이블 외에 아직 병합되지 않은 참조 테이블은 일회용 MySQL에서만 만든다.
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.flyway.locations", () -> "classpath:db/migration");
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///notifications");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired NotificationService service;
    @Autowired NotificationRepository repository;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper mapper;

    @Test
    void cleanupReleasesDelegationReferenceAndKeepsOtherRecipients(
            @Autowired UserRepository users) {
        service.create("invite", 1, DELEGATION_INVITED, "지정 요청", "내용", 3L, null, null);
        String unrelated = service.create("other", 2, DELIVERY_FAILED, "발송 실패", "내용", null, 4L, 5L);
        var participant = users.findById(1L).orElseThrow();

        NotificationTestCleanup.deleteFor(jdbc, null, participant);
        NotificationTestCleanup.deleteFor(jdbc, participant);

        assertThat(jdbc.update("DELETE FROM delegations WHERE id = 3")).isOne();
        assertThat(service.inbox(1).items()).isEmpty();
        assertThat(service.inbox(2).items()).extracting(Notifications.Item::notificationId)
                .containsExactly(unrelated);
    }

    @Test
    void sortsByTimeThenIdAndReturnsOnlyMemberNotifications() {
        LocalDateTime time = LocalDateTime.of(2026, 12, 18, 15, 0);
        String first = saveAt(time);
        String second = saveAt(time);
        String older = saveAt(time.minusSeconds(1));
        assertThat(service.inbox(2).items()).isEmpty();
        var items = service.inbox(1).items();
        assertThat(items).extracting(Notifications.Item::notificationId).containsExactly(second, first, older);
        assertThat(items.getFirst().createdAt().toString()).isEqualTo("2026-12-19T00:00+09:00");
        assertThat(items.getFirst().handoverId()).isEqualTo("ho_example");
        assertThat(items.getFirst().taskId()).isEqualTo("tk_example");
    }

    @Test
    void replayPreservesReadStateAndAllowsNewDeadline() {
        var first = service.create("5:20270101", 1, EXPIRING_SOON, "예정", "내용", null, null, 5L);
        service.markRead(1, first);
        assertThat(service.create("5:20270101", 1, EXPIRING_SOON, "재시도", "내용", null, null, 5L))
                .isEqualTo(first);
        assertThat(service.inbox(1).items()).singleElement().satisfies(item -> {
            assertThat(item.read()).isTrue();
            assertThat(item.title()).isEqualTo("예정");
        });
        assertThat(service.create("5:20270102", 1, EXPIRING_SOON, "예정", "내용", null, null, 5L))
                .isNotEqualTo(first);
    }

    private String saveAt(LocalDateTime time) {
        return repository.save(new Notification(java.util.UUID.randomUUID().toString(), 1, TASK_REJECTED, "업무 거절", "내용", null, 4L, 5L, time))
                .getPublicId();
    }

    @Test
    void returnsPublicDelegationIdAndOmitsAbsentLinks() {
        String id = service.create("event", 1, DELEGATION_INVITED, "지정 요청", "내용", 3L, null, null);
        String json = mapper.writeValueAsString(service.inbox(1));
        assertThat(json).contains(id, "dl_example", "DELEGATION_INVITED")
                .doesNotContain("userId", "taskId", "handoverId", "null");
    }

    @Test
    void repeatedReadChangesOneRowOnly() {
        String id = service.create("event", 1, DELIVERY_FAILED, "발송 실패", "내용", null, 4L, 5L);
        service.markRead(1, id);
        service.markRead(1, id);
        assertThat(repository.markUnreadAsRead(1, id)).isZero();
        assertThat(service.inbox(1).items().getFirst().read()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE is_read", Long.class))
                .isEqualTo(1L);
    }

    @Test
    void hidesForeignAndMissingNotifications() {
        String id = service.create("event", 1, EXPIRING_SOON, "만료 예정", "내용", null, null, 5L);
        assertThatThrownBy(() -> service.markRead(2, id)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.markRead(1, "nt_missing")).isInstanceOf(NoSuchElementException.class);
        assertThat(service.inbox(1).items().getFirst().read()).isFalse();
    }
}
