package com.lifekit.backend.accesslog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.auth.service.JwtTokenService;
import com.lifekit.backend.user.repository.UserRepository;
import com.lifekit.backend.expiry.repository.ShareExpiryRepository;
import com.lifekit.backend.expiry.scheduler.ShareExpiryProcessor;
import com.lifekit.backend.expiry.service.ShareExpiryService;
import com.lifekit.backend.handover.end.repository.HandoverEndRepository;
import com.lifekit.backend.handover.end.service.HandoverEndService;
import com.lifekit.backend.life.service.LifeEncryptionService;
import com.lifekit.backend.snapshot.SnapshotContext;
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
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.mysql.MySQLContainer;

@SpringBootTest(properties = "spring.flyway.locations=classpath:db/migration")
class AccessConcurrencyIntegrationTest {

    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withPassword(UUID.randomUUID().toString());

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws Exception {
        MYSQL.start();
        // 잠금 대기 관측 권한은 폐기할 테스트 DB 내부에서만 부여한다.
        try (var connection = java.sql.DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("GRANT SELECT ON performance_schema.data_lock_waits TO 'test'@'%'");
            statement.execute("GRANT SELECT ON performance_schema.data_locks TO 'test'@'%'");
            statement.execute("GRANT SELECT ON performance_schema.events_errors_summary_global_by_error TO 'test'@'%'");
        }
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

    @Autowired TransactionTemplate transactions;
    @Autowired TaskAccessTokenService tokens;
    @Autowired LifeEncryptionService encryption;
    @Autowired HandoverEndService end;
    @Autowired ShareExpiryProcessor processor;
    @Autowired ShareExpiryService expiry;
    @MockitoSpyBean HandoverEndRepository ending;
    @MockitoSpyBean ShareExpiryRepository expiring;
    private MockMvc mvc;

    @BeforeEach
    void setup(@Autowired WebApplicationContext context, @Autowired FilterChainProxy chain) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(chain).build();
    }

    @ParameterizedTest
    @CsvSource({"1,false", "2,true"})
    void closureFirstDeniesWaitingRead(long id, boolean expire) throws Exception {
        String token = acceptedTask(id, false);
        read(token, true);
        long before = deadlocks();
        // 두 처리기가 인계 배타 잠금을 얻은 직후, 업무를 변경하기 직전에만 멈춘다.
        var locked = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        Answer<Object> pause = call -> {
            locked.countDown();
            assertThat(proceed.await(20, TimeUnit.SECONDS)).isTrue();
            return call.callRealMethod();
        };
        if (expire) {
            doAnswer(pause).when(expiring).expireIfDue(eq(id), any());
        } else {
            // MANDATORY 트랜잭션 프록시는 실제 종료 요청에서만 실행한다.
            HandoverEndRepository target = AopTestUtils.getUltimateTargetObject(ending);
            doAnswer(pause).when(target).lockTasks(id);
        }
        try (var pool = Executors.newFixedThreadPool(2)) {
            var closing = pool.submit(() -> close(id, expire));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var reading = pool.submit(() -> { read(token, false); return null; });
            try {
                awaitLock("handovers");
            } finally {
                proceed.countDown();
            }
            try {
                closing.get(15, TimeUnit.SECONDS);
                reading.get(15, TimeUnit.SECONDS);
            } finally {
                assertThat(deadlocks()).as("InnoDB deadlocks").isEqualTo(before);
            }
        }
        assertHistory(id);
    }

    @ParameterizedTest
    @CsvSource({"3,false", "4,true"})
    void readFirstCommitsBeforeClosureAndNextReadIsDenied(long id, boolean expire) throws Exception {
        String token = acceptedTask(id, false);
        readBeforeChange(id, token, () -> close(id, expire), expire ? "handover_tasks" : "handovers");
        assertHistory(id);
    }

    @ParameterizedTest
    @CsvSource({"5,owner", "6,delegate"})
    void revokeFirstDeniesWaitingRead(long id, String actor) throws Exception {
        String token = acceptedTask(id, true);
        read(token, true);
        long before = deadlocks();
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            // 실제 DEL-04가 잡은 연결 잠금을 커밋 직전까지 유지한다. 다른 세션에는 아직 ACTIVE로 보인다.
            var revoking = pool.submit(() -> transactions.executeWithoutResult(status -> {
                revoke(id, actor);
                locked.countDown();
                try {
                    assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }));
            try {
                assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
                var reading = pool.submit(() -> { read(token, false); return null; });
                awaitLock("delegations");
                release.countDown();
                revoking.get(15, TimeUnit.SECONDS);
                reading.get(15, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
        assertDisconnected(id, before);
    }

    @ParameterizedTest
    @CsvSource({"7,owner", "8,delegate"})
    void readFirstBlocksRevokeThenDeniesNextRead(long id, String actor) throws Exception {
        String token = acceptedTask(id, true);
        long before = deadlocks();
        readBeforeChange(id, token, () -> revoke(id, actor), "delegations");
        assertDisconnected(id, before);
    }

    @ParameterizedTest
    @CsvSource({"9,owner", "10,delegate"})
    void memberRevokeStopsExistingLink(long id, String actor) throws Exception {
        String token = acceptedTask(id, true);
        read(token, true);
        String member = issueMember(participant(id, actor));

        mvc.perform(delete("/api/v1/delegations/{id}", "dg_" + id)
                        .header("Authorization", "Bearer " + member))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(""));

        // 해제 성공 직후부터 기존 문자 링크의 공유 정보 접근을 차단한다.
        read(token, false);
        assertRevokedHistory(id);
    }

    @Test
    void invalidRevokeLeavesLinkAndHistoryIntact() throws Exception {
        long id = 11;
        String token = acceptedTask(id, true);
        db.update("""
                INSERT INTO users(id, public_id, name, phone_number, account_type, created_at, updated_at)
                VALUES (212, 'user_212', 'other', 'dummy-212', 'GENERAL', NOW(), NOW())
                """);
        String path = "/api/v1/delegations/dg_11";
        mvc.perform(delete(path)).andExpect(status().isUnauthorized());
        mvc.perform(delete(path).header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
        // 유효한 회원이어도 연결 당사자가 아니면 해당 연결의 존재를 노출하지 않는다.
        mvc.perform(delete(path).header("Authorization", "Bearer " + issueMember("user_212")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        assertThat(db.queryForObject("SELECT status FROM delegations WHERE id=?", String.class, id))
                .isEqualTo("ACTIVE");
        read(token, true);
        assertThat(db.queryForList("SELECT success FROM access_logs WHERE handover_task_id=?",
                Boolean.class, id)).containsExactly(true);
    }

    private String participant(long id, String actor) {
        return "user_" + ("owner".equals(actor) ? id : id + 100);
    }

    private void revoke(long id, String actor) {
        // DEL-04의 인증 주체를 종료 이벤트까지 전달하기 위해 실제 필터 체인으로 요청한다.
        try {
            mvc.perform(delete("/api/v1/delegations/{id}", "dg_" + id)
                            .header("Authorization", "Bearer " + issueMember(participant(id, actor))))
                    .andExpect(status().isNoContent());
        } catch (Exception e) {
            throw new IllegalStateException("연결 해제 요청 실패", e);
        }
    }

    private void assertDisconnected(long id, long before) {
        assertThat(deadlocks()).isEqualTo(before);
        assertRevokedHistory(id);
    }

    private void assertRevokedHistory(long id) {
        assertThat(db.queryForObject("SELECT status FROM delegations WHERE id=?", String.class, id))
                .isEqualTo("REVOKED");
        // 연결 해제만으로도 접근을 거부해야 한다. 종료·만료의 토큰 회수를 전제로 하지 않는다.
        assertThat(db.queryForList("""
                SELECT success FROM access_logs WHERE handover_task_id=?
                  AND action='READ_SHARED_INFO' ORDER BY id
                """, Boolean.class, id)).containsExactly(true, false);
    }

    private void readBeforeChange(long id, String token, Runnable change, String waitingOn) throws Exception {
        // 사본 행을 잠가 열람이 인계·업무 잠금을 유지한 채 조회 단계에서 대기하게 만든다.
        try (var pool = Executors.newFixedThreadPool(2);
             var gate = db.getDataSource().getConnection()) {
            gate.setAutoCommit(false);
            try (var statement = gate.prepareStatement(
                    "SELECT id FROM handover_task_fields WHERE handover_task_id=? FOR UPDATE")) {
                statement.setLong(1, id);
                statement.executeQuery().close();
            }
            var reading = pool.submit(() -> { read(token, true); return null; });
            awaitLock("handover_task_fields");
            var closing = pool.submit(change);
            try {
                awaitLock(waitingOn);
            } finally {
                gate.rollback();
            }
            reading.get(15, TimeUnit.SECONDS);
            closing.get(15, TimeUnit.SECONDS);
        }
        read(token, false);
    }

    private long deadlocks() {
        return db.queryForObject("""
                SELECT SUM_ERROR_RAISED FROM performance_schema.events_errors_summary_global_by_error
                WHERE ERROR_NUMBER=1213
                """, Long.class);
    }

    private void awaitLock(String table) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            if (db.queryForObject("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME=?
                    """, Integer.class, table) > 0) return;
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("잠금 대기 미확인: " + table);
    }

    private void close(long id, boolean expire) {
        if (expire) {
            db.update("UPDATE handover_tasks SET share_until=UTC_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE id=?", id);
            processor.expireTasks(expiry.currentPolicy());
        } else {
            end.end(id, "ho_" + id, UUID.randomUUID().toString());
        }
    }

    private void read(String token, boolean allowed) throws Exception {
        var result = mvc.perform(get("/api/v1/guest/request/work").header("Authorization", "Bearer " + token))
                .andExpect(header().string("Cache-Control", "no-store"));
        if (allowed) {
            result.andExpect(status().isOk()).andExpect(jsonPath("$.sharedInfo[0].value").value("test-value"));
        } else {
            result.andExpect(status().isGone()).andExpect(jsonPath("$.code").value("ACCESS_ENDED"))
                    .andExpect(jsonPath("$.sharedInfo").doesNotExist()).andExpect(jsonPath("$.records").doesNotExist());
        }
    }

    private void assertHistory(long id) {
        assertThat(db.queryForList("""
                SELECT l.success FROM access_logs l JOIN task_access_tokens k ON k.id=l.access_token_id
                WHERE l.handover_task_id=? AND k.handover_task_id=? AND k.revoked_at IS NOT NULL
                  AND l.action='READ_SHARED_INFO' ORDER BY l.id
                """, Boolean.class, id, id)).containsExactly(true, false);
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

    private String acceptedTask(long id, boolean delegated) {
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
        var context = new SnapshotContext(id, UUID.randomUUID().toString());
        db.update("""
                INSERT INTO handover_task_fields(handover_task_id, snapshot_uid, label_ciphertext, value_ciphertext)
                VALUES (?, ?, ?, ?)
                """, id, context.uid(), encryption.encrypt("test-label", context.label()),
                encryption.encrypt("test-value", context.value()));
        if (delegated) {
            connectDelegate(id);
        }
        String token = tokens.issue(id, deadline).forDelivery();
        db.update("UPDATE handover_tasks SET status='ACCEPTED', accepted_at=UTC_TIMESTAMP(6) WHERE id=?", id);
        return token;
    }
}
