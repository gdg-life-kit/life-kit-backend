package com.lifekit.backend.tasklink;

import static org.assertj.core.api.Assertions.*;

import com.lifekit.backend.handover.end.service.EndLinkRevoker;
import com.lifekit.backend.handover.end.service.HandoverEndException;
import com.lifekit.backend.handover.end.service.HandoverEndService;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsMessageService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskLinkException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.IllegalTransactionStateException;

@SpringBootTest(properties = {
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///end_link",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/handover-end/schema.sql")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        "CREATE TABLE task_progress_logs (id BIGINT PRIMARY KEY)",
        // #60 참조 데이터의 열 목록은 유지하면서 #32 발송 직전 연락처 일치 여부를 검사한다.
        "ALTER TABLE handover_recipients ADD recipient_phone_number VARCHAR(20) DEFAULT 'dummy' INVISIBLE"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/db/migration/V14__create_idempotency_keys.sql", "/db/migration/V12__create_task_access_tokens.sql",
        "/db/migration/V13__create_sms_messages.sql"
})
@Sql(statements = {"DELETE FROM sms_messages", "DELETE FROM task_access_tokens", "DELETE FROM idempotency_keys"})
@Sql("/handover-end/data.sql")
class HandoverEndLinkIntegrationTest {

    @Autowired HandoverEndService ends;
    @Autowired TaskAccessTokenService tokens;
    @Autowired SmsMessageService sms;
    @Autowired JdbcTemplate jdbc;
    private final String key = UUID.randomUUID().toString();
    private final LocalDateTime deadline = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);

    @BeforeEach
    void prepare() {
        jdbc.update("UPDATE handover_tasks SET share_until = ? WHERE id IN (1, 4, 5, 8)", deadline);
        jdbc.update("UPDATE task_share_settings SET share_until = ? WHERE task_template_id = 11", deadline);
    }

    @Test
    void delegateEndsAllLinksAndReplayPreservesHistory() {
        var current = tokens.issue(1, deadline);
        var other = tokens.issue(8, deadline);
        // 링크는 응답 전에 발급된다. 완료·거절로 바뀐 뒤에도 종료 대상에 포함한다.
        jdbc.update("UPDATE handover_tasks SET status='PENDING' WHERE id IN (4,5)");
        tokens.issue(4, deadline);
        tokens.issue(5, deadline);
        jdbc.update("UPDATE handover_tasks SET status='COMPLETED' WHERE id=4");
        jdbc.update("UPDATE handover_tasks SET status='REJECTED' WHERE id=5");
        sms.enqueue(1, "dummy");

        var result = ends.end(2, "ho_A", key);
        assertThat(ends.end(2, "ho_A", key).endedAt()).isEqualTo(result.endedAt());
        var at = result.endedAt().withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        assertThat(jdbc.queryForList("SELECT revoked_at FROM task_access_tokens WHERE handover_task_id IN (1,4,5)",
                LocalDateTime.class)).containsExactly(at, at, at);
        assertThat(jdbc.queryForList("SELECT status FROM handover_tasks WHERE id IN (4,5) ORDER BY id",
                String.class)).containsExactly("COMPLETED", "REJECTED");
        assertThat(jdbc.queryForObject("SELECT stop_reason FROM sms_messages", String.class)).isEqualTo("HANDOVER_ENDED");
        assertThatThrownBy(() -> tokens.resolve(current.forDelivery())).hasMessage("ACCESS_ENDED");
        assertThatThrownBy(() -> tokens.issue(1, deadline)).hasMessage("ACCESS_ENDED");
        assertThat(tokens.resolveTaskId(other.forDelivery())).isEqualTo(8);
    }

    @Test
    void noSeparateTransactionOrUnauthorizedEnd(@Autowired EndLinkRevoker links) {
        var current = tokens.issue(1, deadline);
        assertThatThrownBy(() -> links.revokeAll(1, deadline)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> ends.end(3, "ho_A", key)).isInstanceOfSatisfying(HandoverEndException.class,
                e -> assertThat(e.getCode()).isEqualTo(HandoverEndException.Code.FORBIDDEN));
        assertThat(tokens.resolveTaskId(current.forDelivery())).isOne();
    }

    @Test
    void laterFailureRollsBackRevocationAndAllowsSameKeyRetry() {
        var current = tokens.issue(1, deadline);
        long message = sms.enqueue(1, "dummy");
        // 토큰 회수와 예약 중단 이후 실행되는 원본 기한 초기화만 실패시킨다.
        jdbc.execute("ALTER TABLE task_share_settings ADD CONSTRAINT keep_date "
                + "CHECK (task_template_id <> 11 OR share_until IS NOT NULL)");
        try {
            assertThatThrownBy(() -> ends.end(1, "ho_A", key)).isInstanceOfSatisfying(HandoverEndException.class,
                    e -> assertThat(e.getCode()).isEqualTo(HandoverEndException.Code.INTERNAL_ERROR));
            assertThat(tokens.resolveTaskId(current.forDelivery())).isOne();
            assertThat(sms.dueIds(10)).containsExactly(message);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_keys", Integer.class)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE task_share_settings DROP CHECK keep_date");
        }
        ends.end(1, "ho_A", key);
        assertThatThrownBy(() -> tokens.resolve(current.forDelivery())).hasMessage("ACCESS_ENDED");
    }

    @Test
    void endingDuringProviderCallInvalidatesIssuedLinkEvenAfterAcceptance() {
        long message = sms.enqueue(1, "dummy");
        assertThat(sms.dispatch(message, (attempt, task, phone, token) -> {
            assertThat(tokens.resolveTaskId(token.forDelivery())).isOne();
            ends.end(1, "ho_A", key);
            assertThatThrownBy(() -> tokens.resolve(token.forDelivery()))
                    .isInstanceOf(TaskLinkException.class).hasMessage("ACCESS_ENDED");
            return new SmsSender.Accepted(attempt.providerKey());
        })).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM sms_messages", String.class)).isEqualTo("SENT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_access_tokens WHERE revoked_at IS NOT NULL",
                Integer.class)).isOne();
    }
}
