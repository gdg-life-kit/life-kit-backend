package com.lifekit.backend.tasklink.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskLinkException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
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
@Sql("/tasklink/tasks.sql")
class TaskLinkTimeZoneTest {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        // JVM 기본 시간대를 바꾸지 않고 CI(UTC)와 국내 개발 환경에서 모두 시차를 만든다.
        var offset = ZoneId.systemDefault().getRules().getOffset(Instant.now());
        String zone = offset.equals(ZoneOffset.UTC) ? "Asia/Seoul" : "UTC";
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///link_zone?serverTimezone=" + zone);
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired TaskAccessTokenService service;
    @Autowired TaskAccessTokenRepository repository;
    @Autowired JdbcTemplate jdbc;

    @Test
    void preservesUtcDeadlineAcrossIssuanceAndBothAccessChecks() {
        var deadline = LocalDateTime.now(ZoneOffset.UTC).plusHours(1).withNano(123_456_000);
        jdbc.update("UPDATE handover_tasks SET share_until = ? WHERE id = 1", deadline);
        // 문자 발송 가드와 동일하게 DATETIME(6)을 시간대 변환 없이 읽는다.
        var fromGuard = jdbc.queryForObject("SELECT share_until FROM handover_tasks WHERE id = 1",
                (row, index) -> row.getObject(1, LocalDateTime.class));
        assertThat(fromGuard).isEqualTo(deadline);
        assertThat(repository.lockPendingDeadline(1)).contains(deadline);

        var issued = service.issue(1, fromGuard);
        long tokenId = service.resolve(issued.forDelivery()).tokenId();
        var storedExpiry = jdbc.queryForObject("SELECT expires_at FROM task_access_tokens WHERE id = ?",
                (row, index) -> row.getObject(1, LocalDateTime.class), tokenId);
        assertThat(storedExpiry).isEqualTo(deadline);
        var read = repository.lockCurrentAccess(tokenId, 1).orElseThrow();
        var write = repository.findAccessForWrite(tokenId, 1).orElseThrow();
        for (var access : List.of(read, write)) {
            assertThat(access.getShareUntil()).isEqualTo(deadline);
            assertThat(access.getExpiresAt()).isEqualTo(deadline);
        }

        assertThatThrownBy(() -> service.issue(1, deadline.plusNanos(1_000)))
                .isInstanceOf(TaskLinkException.class).hasMessage("ACCESS_ENDED");
        jdbc.update("UPDATE handover_tasks SET share_until = UTC_TIMESTAMP(6) WHERE id = 1");
        assertThatThrownBy(() -> service.resolve(issued.forDelivery()))
                .isInstanceOf(TaskLinkException.class).hasMessage("ACCESS_ENDED");
    }
}
