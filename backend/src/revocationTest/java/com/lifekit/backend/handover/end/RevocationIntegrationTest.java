package com.lifekit.backend.handover.end;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;

import com.lifekit.backend.auth.service.JwtTokenService;
import com.lifekit.backend.user.repository.UserRepository;
import com.lifekit.backend.handover.end.service.HandoverEndException;
import com.lifekit.backend.handover.end.service.HandoverEndService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.mysql.MySQLContainer;

@SpringBootTest(properties = "spring.flyway.locations=classpath:db/migration")
class RevocationIntegrationTest {

    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withPassword(UUID.randomUUID().toString());

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws Exception {
        MYSQL.start();
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
    }

    @AfterAll
    static void shutdown() {
        MYSQL.stop();
    }


    @Autowired JdbcTemplate db;
    @Autowired JwtTokenService jwt;
    @Autowired UserRepository users;

    private String issueMember(String publicId) {
        return jwt.issue(users.findByPublicId(publicId).orElseThrow()).getTokenValue();
    }

    @Autowired TaskAccessTokenService tokens;
    @Autowired HandoverEndService end;
    private MockMvc mvc;

    @BeforeEach
    void setup(@Autowired WebApplicationContext context, @Autowired FilterChainProxy chain) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(chain).build();
    }

    @ParameterizedTest
    @CsvSource({"1,1,0", "2,102,1"})
    void revokeAndRepeat(long id, long actor, int retries) throws Exception {
        prepare(id, retries);
        assertThat(revoke(id, actor)).isEqualTo(204);
        assertThat(revoke(id, actor)).isEqualTo(204);
        assertClosed(id, actor);
    }

    @Test
    void disconnectDoesNotEndUnrelatedHandover() throws Exception {
        prepare(5, 0);
        db.update("UPDATE handovers SET delegation_id=NULL, initiated_by=owner_id, handover_type='SELF' WHERE id=5");
        assertThat(revoke(5, 5)).isEqualTo(204);
        assertThat(db.queryForObject("SELECT status FROM delegations WHERE id=5", String.class)).isEqualTo("REVOKED");
        assertThat(db.queryForObject("SELECT status FROM handovers WHERE id=5", String.class)).isEqualTo("ACTIVE");
        assertThat(db.queryForObject("SELECT status FROM sms_messages WHERE handover_task_id=5", String.class))
                .isEqualTo("QUEUED");
        assertThat(db.queryForObject("SELECT revoked_at IS NULL FROM task_access_tokens WHERE handover_task_id=5",
                Boolean.class)).isTrue();
    }

    @Test
    void failureStoppingSmsRollsBackAndAllowsRetry() throws Exception {
        prepare(3, 1);
        // 일회용 DB에서 마지막 문자 갱신만 실패시켜 선행 변경의 롤백을 확인한다.
        db.execute("""
                ALTER TABLE sms_messages ADD CONSTRAINT fail_stop
                CHECK (handover_task_id <> 3 OR stop_reason IS NULL)
                """);
        try {
            assertThat(revoke(3, 3)).isEqualTo(500);
            assertThat(db.queryForObject("""
                    SELECT COUNT(*) FROM delegations d JOIN handovers h ON h.delegation_id=d.id
                    JOIN handover_recipients r ON r.handover_id=h.id
                    JOIN handover_tasks t ON t.handover_recipient_id=r.id JOIN task_access_tokens k ON k.handover_task_id=t.id
                    JOIN sms_messages m ON m.handover_task_id=t.id
                    WHERE d.id=3 AND d.status='ACTIVE' AND h.status='ACTIVE' AND h.ended_at IS NULL
                    AND t.access_revoked_at IS NULL AND k.revoked_at IS NULL AND m.status='QUEUED'
                    AND m.next_retry_at IS NOT NULL
                    """, Integer.class)).isEqualTo(1);
        } finally {
            db.execute("ALTER TABLE sms_messages DROP CHECK fail_stop");
        }
        assertThat(revoke(3, 103)).isEqualTo(204);
        assertClosed(3, 103);
    }

    @Test
    void manualEndAndDisconnectHaveOneWinner() throws Exception {
        prepare(4, 0);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var manual = pool.submit(() -> {
                start.await();
                try {
                    end.end(4, "ho_4", UUID.randomUUID().toString());
                    return 4L;
                } catch (HandoverEndException e) {
                    assertThat(e.getCode().name()).isEqualTo("HANDOVER_ENDED");
                    return 104L;
                }
            });
            var disconnect = pool.submit(() -> { start.await(); return revoke(4, 104); });
            start.countDown();
            assertThat(disconnect.get(20, TimeUnit.SECONDS)).isEqualTo(204);
            assertClosed(4, manual.get(20, TimeUnit.SECONDS));
        }
    }

    private int revoke(long id, long actor) throws Exception {
        var result = mvc.perform(delete("/api/v1/delegations/{id}", "dg_" + id)
                .header("Authorization", "Bearer " + issueMember("user_" + actor)))
                .andReturn().getResponse();
        if (result.getStatus() == 500) {
            assertThat(result.getContentAsString()).contains("INTERNAL_ERROR").doesNotContain("fail_stop", "sms_messages");
        }
        return result.getStatus();
    }

    private void assertClosed(long id, long actor) {
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM delegations d JOIN handovers h ON h.delegation_id=d.id
                JOIN handover_recipients r ON r.handover_id=h.id JOIN handover_tasks t ON t.handover_recipient_id=r.id
                JOIN task_access_tokens k ON k.handover_task_id=t.id JOIN sms_messages m ON m.handover_task_id=t.id
                WHERE d.id=? AND d.status='REVOKED' AND h.status='ENDED' AND h.ended_by=?
                AND t.access_revoked_at=h.ended_at AND t.status='REVOKED' AND t.version=1
                AND k.revoked_at=h.ended_at AND m.status='FAILED' AND m.stop_reason='HANDOVER_ENDED'
                AND m.next_retry_at IS NULL AND m.version=1
                """, Integer.class, id, actor)).isEqualTo(1);
    }

    private void connectDelegate(long id) {
        long delegate = id + 100;
        db.update("""
                INSERT INTO users(id, public_id, name, phone_number, account_type, created_at, updated_at)
                VALUES (?, ?, 'delegate', ?, 'DELEGATE_ONLY', NOW(), NOW())
                """, delegate, "user_" + delegate, "dummy-" + delegate);
        db.update("""
                INSERT INTO delegations(id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'delegate', 'ACTIVE', NOW(), NOW())
                """, id, "dg_" + id, id, delegate);
        db.update("""
                UPDATE handovers SET delegation_id=?, initiated_by=?, handover_type='DELEGATE', situation='EMERGENCY'
                WHERE id=?
                """, id, delegate, id);
    }

    private void prepare(long id, int retries) {
        db.update("""
                INSERT INTO users(id, public_id, name, phone_number, account_type, created_at, updated_at)
                VALUES (?, ?, 'owner', ?, 'GENERAL', NOW(), NOW())
                """, id, "user_" + id, "dummy-" + id);
        db.update("INSERT INTO contacts(id, user_id, name, phone_number) VALUES (?, ?, 'recipient', 'dummy')", id, id);
        db.update("""
                INSERT INTO task_templates(id, public_id, user_id, contact_id, category, title)
                VALUES (?, ?, ?, ?, 'HOME', '업무')
                """, id, "tk_" + id, id, id);
        db.update("""
                INSERT INTO handovers(id, public_id, owner_id, initiated_by, handover_type, situation)
                VALUES (?, ?, ?, ?, 'SELF', 'OTHER')
                """, id, "ho_" + id, id, id);
        db.update("""
                INSERT INTO handover_recipients(id, handover_id, contact_id, recipient_name, recipient_phone_number)
                VALUES (?, ?, ?, 'recipient', 'dummy')
                """, id, id, id);
        var deadline = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);
        db.update("""
                INSERT INTO handover_tasks(id, public_id, handover_recipient_id, task_template_id, title, share_until)
                VALUES (?, ?, ?, ?, '업무', ?)
                """, id, "rq_" + id, id, id, deadline);
        connectDelegate(id);
        tokens.issue(id, deadline);
        db.update("""
                INSERT INTO sms_messages(handover_task_id, message_type, recipient_phone_number, retry_count, next_retry_at)
                VALUES (?, 'TASK_REQUEST', 'dummy', ?, UTC_TIMESTAMP(6))
                """, id, retries);
    }
}
