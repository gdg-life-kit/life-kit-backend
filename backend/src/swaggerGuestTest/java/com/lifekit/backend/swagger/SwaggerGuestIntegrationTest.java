package com.lifekit.backend.swagger;

import static org.assertj.core.api.Assertions.assertThat;

import com.lifekit.backend.handover.start.repository.StartSourceRepository.SourceField;
import com.lifekit.backend.handover.start.service.SnapshotCipher;
import com.lifekit.backend.life.service.LifeEncryptionService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.json.JsonMapper;

@ActiveProfiles("dev")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///swagger_guest",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.flyway.locations=classpath:db/migration,classpath:db/backend-b",
        "lifekit.sms.enabled=false"
})
class SwaggerGuestIntegrationTest {

    @Autowired JdbcTemplate db;
    @Autowired TaskAccessTokenService tokens;
    @Autowired LifeEncryptionService encryption;
    @Autowired SnapshotCipher cipher;
    @Autowired PasswordEncoder passwords;
    @Autowired JsonMapper json;

    @Test
    void authorizeAndExecuteThroughBrowser(@LocalServerPort int port) throws Exception {
        String phone = "01000000000";
        String password = UUID.randomUUID().toString();
        db.update("""
                INSERT INTO users(id, public_id, name, phone_number, password_hash, account_type, created_at, updated_at)
                VALUES (1, 'user_a', 'owner', ?, ?, 'GENERAL', NOW(), NOW())
                """, phone, passwords.encode(password));
        db.update("INSERT INTO contacts(id, user_id, name, phone_number) VALUES (1, 1, 'recipient', 'dummy')");
        db.update("""
                INSERT INTO handovers(id, public_id, owner_id, initiated_by, handover_type, situation)
                VALUES (1, 'ho_A', 1, 1, 'SELF', 'OTHER')
                """);
        db.update("""
                INSERT INTO handover_recipients(id, handover_id, contact_id, recipient_name, recipient_phone_number)
                VALUES (1, 1, 1, 'recipient', 'dummy')
                """);

        var fixture = Map.of("phone", phone, "password", password,
                "active", issue(1), "reject", issue(2), "expired", issue(3));
        db.update("UPDATE handover_tasks SET share_until=UTC_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE id=3");

        // 브라우저에는 테스트 서버의 주소만 지정하고 키와 DB 환경변수는 상속하지 않는다.
        var builder = new ProcessBuilder("node", System.getProperty("swagger.script"), "--guest");
        builder.environment().keySet().removeIf(name -> !name.matches(
                "(?i)PATH|SYSTEMROOT|TEMP|TMP|HOME|USERPROFILE|LOCALAPPDATA|APPDATA|CHROME_PATH|NODE_PATH"));
        builder.environment().put("SWAGGER_PORT", Integer.toString(port));
        builder.environment().put("SWAGGER_NOTIFICATIONS", "true");
        var browser = builder.redirectOutput(ProcessBuilder.Redirect.INHERIT)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            try (var input = browser.getOutputStream()) {
                input.write(json.writeValueAsBytes(fixture));
            }
            assertThat(browser.waitFor(120, TimeUnit.SECONDS)).isTrue();
            assertThat(browser.exitValue()).isZero();
        } finally {
            if (browser.isAlive()) {
                browser.descendants().forEach(ProcessHandle::destroyForcibly);
                browser.destroyForcibly();
            }
        }
        assertThat(db.queryForObject("SELECT COUNT(*) FROM task_progress_logs", Integer.class)).isEqualTo(2);
    }

    private String issue(long id) {
        db.update("""
                INSERT INTO task_templates(id, public_id, user_id, contact_id, category, title)
                VALUES (?, ?, 1, 1, 'HOME', '업무')
                """, id, "tk_" + id);
        var deadline = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);
        db.update("""
                INSERT INTO handover_tasks(id, public_id, handover_recipient_id, task_template_id, title, share_until)
                VALUES (?, ?, 1, ?, '업무', ?)
                """, id, "rq_" + id, id, deadline);
        String uid = UUID.randomUUID().toString();
        var source = new SourceField(id, 7, 1, "le_A",
                encryption.encrypt("test-label", "user_a:le_A:label"),
                encryption.encrypt("test-value", "user_a:le_A:value"));
        var field = cipher.reencrypt(id, source, uid);
        db.update("""
                INSERT INTO handover_task_fields(handover_task_id, snapshot_uid, label_ciphertext, value_ciphertext)
                VALUES (?, ?, ?, ?)
                """, id, uid, field.label(), field.value());
        return tokens.issue(id, deadline).forDelivery();
    }
}
