package com.lifekit.backend.tasklink.repository;

import static org.assertj.core.api.Assertions.*;

import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskLinkException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS,
        statements = "CREATE TABLE handover_tasks (id BIGINT PRIMARY KEY, handover_recipient_id BIGINT NOT NULL)")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "file:db/pending/create_task_access_tokens.sql")
@Sql(statements = "INSERT INTO handover_tasks VALUES (1, 10), (2, 10), (3, 20)")
class TaskAccessTokenRepositoryTest {

    // #21 병합 전에도 같은 담당자가 맡은 두 업무를 별도의 요청으로 검증한다.
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///tasklink");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired TaskAccessTokenService service;
    @Autowired JdbcTemplate jdbc;
    private final LocalDateTime deadline = LocalDateTime.now(ZoneOffset.UTC).plusDays(1);

    @Test
    void storesOnlyTheDigestAndAllowsRepeatedAccessToOneTask() throws Exception {
        String value = service.issue(1, deadline).forDelivery();
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.US_ASCII)));
        String stored = jdbc.queryForObject("SELECT token_hash FROM task_access_tokens", String.class);
        // 검증 실패 시에도 테스트 출력에 원문을 노출하지 않는다.
        assertThat(expected.equals(stored)).isTrue();
        assertThat(service.resolveTaskId(value)).isEqualTo(1);
        assertThat(service.resolveTaskId(value)).isEqualTo(1);
    }

    @Test
    void rejectsTamperingWithoutEchoingInput() {
        String value = service.issue(1, deadline).forDelivery();
        String changed = (value.startsWith("A") ? "B" : "A") + value.substring(1);
        assertThatThrownBy(() -> service.resolveTaskId(changed))
                .isInstanceOf(TaskLinkException.class).hasMessage("INVALID_LINK");
    }

    @Test
    void repeatedRevocationPreservesFirstTimestampAndOtherTasks() {
        String first = service.issue(1, deadline).forDelivery();
        String second = service.issue(2, deadline).forDelivery();
        String third = service.issue(3, deadline).forDelivery();
        assertThat(service.resolveTaskId(first)).isEqualTo(1);
        assertThat(service.resolveTaskId(second)).isEqualTo(2);
        assertThat(service.revokeForTasks(Set.of(1L, 3L))).isEqualTo(2);
        LocalDateTime original = revokedAt();
        assertThat(original).isNotNull();
        assertThat(service.revokeForTasks(Set.of(1L, 3L))).isZero();
        assertThat(revokedAt()).isEqualTo(original);
        assertThatThrownBy(() -> service.resolveTaskId(first))
                .isInstanceOf(TaskLinkException.class).hasMessage("ACCESS_ENDED");
        assertThatThrownBy(() -> service.resolveTaskId(third))
                .isInstanceOf(TaskLinkException.class).hasMessage("ACCESS_ENDED");
        assertThat(service.resolveTaskId(second)).isEqualTo(2);
    }

    @Test
    void expiredTokenIsRejectedBeforeCleanup() {
        String value = service.issue(1, deadline).forDelivery();
        jdbc.update("""
                UPDATE task_access_tokens SET created_at = UTC_TIMESTAMP() - INTERVAL 2 DAY,
                       expires_at = UTC_TIMESTAMP() - INTERVAL 1 DAY WHERE handover_task_id = 1
                """);
        assertThatThrownBy(() -> service.resolveTaskId(value))
                .isInstanceOf(TaskLinkException.class).hasMessage("ACCESS_ENDED");
    }

    private LocalDateTime revokedAt() {
        return jdbc.queryForObject("SELECT revoked_at FROM task_access_tokens WHERE handover_task_id = 1",
                LocalDateTime.class);
    }
}
