package com.lifekit.backend.schema;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

// 인계 저장소의 전용 컨테이너와 별도로 회원 테스트가 사용하는 공용 MySQL을 확인한다.
@SpringBootTest
@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "TEST_DB_URL", matches = "jdbc:mysql://[^/]+/life_kit_test.*")
class BackendBSharedSchemaTest {

    @Test
    void appliesAllMigrationsToSharedDatabase(@Autowired JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("life_kit_test");
        assertThat(jdbc.queryForList("""
                SELECT version FROM flyway_schema_history WHERE success = 1 ORDER BY installed_rank
                """, String.class)).containsExactly(
                "1", "2", "3", "4", "5", "6", "7", "8",
                "9", "10", "11", "12", "13", "14", "15", "16", "17");

        List<String> tables = jdbc.queryForList("""
                SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()
                """, String.class);
        assertThat(tables).contains("handovers", "handover_recipients", "handover_tasks",
                "handover_task_fields", "task_progress_logs", "task_access_tokens", "sms_messages",
                "idempotency_keys", "notification_settings", "notifications", "access_logs");
    }
}
