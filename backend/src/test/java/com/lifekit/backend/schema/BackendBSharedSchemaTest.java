package com.lifekit.backend.schema;

import java.sql.DriverManager;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

// 인계 저장소의 전용 컨테이너와 별도로 회원 테스트가 사용하는 공용 MySQL을 확인한다.
@SpringBootTest
class BackendBSharedSchemaTest {

    @Test
    void appliesAllMigrationsToSharedDatabase(@Autowired JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("life_kit_test");
        // 추가 마이그레이션은 허용하되 기존 정식 적용 순서는 유지한다.
        assertThat(jdbc.queryForList("""
                SELECT version FROM flyway_schema_history WHERE success = 1 ORDER BY installed_rank
                """, String.class)).startsWith(
                "1", "2", "3", "4", "5", "6", "7", "8",
                "9", "10", "11", "12", "13", "14", "15", "16", "17");

        List<String> tables = jdbc.queryForList("""
                SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()
                """, String.class);
        assertThat(tables).contains("handovers", "handover_recipients", "handover_tasks",
                "handover_task_fields", "task_progress_logs", "task_access_tokens", "sms_messages",
                "idempotency_keys", "notification_settings", "notifications", "access_logs");
    }

    @Test
    void upgradesExistingSchemaWithoutLosingDataOrReapplyingScripts() throws Exception {
        String url = "jdbc:tc:mysql:8.4:///upgrade";
        // Flyway가 연결을 반환해도 같은 일회용 MySQL을 유지한다.
        try (var connection = DriverManager.getConnection(url, "test", "test");
             var statement = connection.createStatement()) {
            Flyway.configure().dataSource(url, "test", "test").target("10").load().migrate();
            statement.executeUpdate("""
                    INSERT INTO users (public_id, name, phone_number, account_type, created_at, updated_at)
                    VALUES ('u_upgrade', '테스트', 'dummy-upgrade', 'GENERAL', NOW(), NOW())
                    """);

            Flyway flyway = Flyway.configure().dataSource(url, "test", "test").load();
            assertThat(flyway.migrate().migrationsExecuted).isGreaterThanOrEqualTo(7);
            flyway.validate();
            assertThat(flyway.migrate().migrationsExecuted).isZero();
            try (var rows = statement.executeQuery("SELECT name FROM users WHERE public_id = 'u_upgrade'")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo("테스트");
            }
        }
    }
}
