package com.lifekit.backend.tasklink.repository;

import static com.lifekit.backend.tasklink.service.TaskLinkAction.*;
import static org.assertj.core.api.Assertions.*;

import com.lifekit.backend.handover.end.service.EndLinkRevoker;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskLinkAction;
import com.lifekit.backend.tasklink.service.TaskLinkCredential;
import com.lifekit.backend.tasklink.service.TaskLinkException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
@Sql("/tasklink/tasks.sql")
class TaskAccessTokenRepositoryTest {

    // 동시성 테스트에서 커밋한 데이터는 전용 MySQL 안에서만 정리한다.
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:tc:mysql:8.4:///tasklink");
        properties.add("spring.datasource.driver-class-name", () -> "org.testcontainers.jdbc.ContainerDatabaseDriver");
    }

    @Autowired TaskAccessTokenService service;
    @Autowired JdbcTemplate jdbc;
    private final LocalDateTime deadline = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);

    @org.junit.jupiter.api.BeforeEach
    void setDeadline() {
        jdbc.update("UPDATE handover_tasks SET share_until = ?", deadline);
    }

    @Test
    void rotatesTheTokenAndRejectsIssuanceAfterClosure() {
        String original = service.issue(1, deadline).forDelivery();
        var first = service.resolve(original);
        var next = service.resolve(service.issue(1, deadline).forDelivery());
        assertThat(next.tokenId()).isNotEqualTo(first.tokenId());
        assertThat(next.handoverTaskId()).isEqualTo(first.handoverTaskId());
        assertThatThrownBy(() -> service.resolve(original)).isInstanceOf(TaskLinkException.class);
        jdbc.update("UPDATE handovers SET status = 'ENDED'");
        assertThatThrownBy(() -> service.issue(1, deadline)).isInstanceOf(TaskLinkException.class);
    }

    @Test
    void rechecksTheIssuedCredentialAfterRevocationWithinTheSameTransaction() {
        var issued = service.issue(1, deadline);
        var headers = Collections.enumeration(Collections.singletonList("Bearer " + issued.forDelivery()));
        var credential = TaskLinkCredential.fromHeaders(headers);
        var access = service.authorizeRequest(credential, TaskLinkAction.PREVIEW).access();
        assertThat(access.handoverTaskId()).isEqualTo(1L);

        service.revokeForTasks(Set.of(1L));
        assertThatThrownBy(() -> service.authorizeRequest(credential, TaskLinkAction.PREVIEW))
                .isInstanceOf(TaskLinkException.class).hasMessage("ACCESS_ENDED");
    }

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

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE handovers SET status = 'ENDED'",
            "UPDATE handovers SET delegation_id = NULL",
            "UPDATE delegations SET status = 'REVOKED'",
            "UPDATE delegations SET owner_id = 99",
            "UPDATE delegations SET delegate_id = 99",
            "UPDATE handover_tasks SET access_revoked_at = UTC_TIMESTAMP(6)",
            "UPDATE handover_tasks SET share_until = UTC_TIMESTAMP(6) - INTERVAL 1 MINUTE"
    })
    void activeTokenCannotOutliveAccess(String change) {
        String token = service.issue(1, deadline).forDelivery();
        assertThat(service.resolveTaskId(token)).isEqualTo(1);
        jdbc.update(change);
        assertThatThrownBy(() -> service.authorize(token, READ_WORK))
                .isInstanceOf(TaskLinkException.class).hasMessage("ACCESS_ENDED");
    }

    @Test
    void ownerInitiatedHandoverDoesNotRequireDelegation() {
        jdbc.update("UPDATE handovers SET initiated_by = owner_id, delegation_id = NULL");
        jdbc.update("UPDATE delegations SET status = 'REVOKED'");
        var token = service.issue(1, deadline).forDelivery();
        assertThat(service.authorize(token, ACCEPT).repeatedDecision()).isFalse();
        jdbc.update("UPDATE handover_tasks SET status = 'ACCEPTED' WHERE id = 1");
        assertThat(service.authorize(token, ACCEPT).repeatedDecision()).isTrue();
        assertThatThrownBy(() -> service.authorize(token, REJECT))
                .isInstanceOf(TaskLinkException.class).hasMessage("REQUEST_DECIDED");
    }

    @Test
    void acceptingAnotherTaskForSameRecipientDoesNotGrantAccess() {
        var first = service.issue(1, deadline).forDelivery();
        var second = service.issue(2, deadline).forDelivery();
        jdbc.update("UPDATE handover_tasks SET status = 'COMPLETED' WHERE id = 2");
        assertThat(service.authorize(second, READ_WORK).access().handoverTaskId()).isEqualTo(2);
        assertThatThrownBy(() -> service.authorize(second, WRITE_RECORD))
                .isInstanceOf(TaskLinkException.class).hasMessage("WORK_COMPLETED");
        assertThatThrownBy(() -> service.authorize(first, READ_WORK))
                .isInstanceOf(TaskLinkException.class).hasMessage("REQUEST_FORBIDDEN");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE handovers SET status = 'ENDED'",
            "UPDATE task_access_tokens SET revoked_at = UTC_TIMESTAMP(6)",
            "UPDATE delegations SET status = 'REVOKED'"
    })
    void seesClosureCommittedByAnotherConnectionDespiteEarlierSnapshot(String change) throws Exception {
        String token = service.issue(1, deadline).forDelivery();
        TestTransaction.flagForCommit();
        TestTransaction.end();
        TestTransaction.start();
        try (var worker = Executors.newSingleThreadExecutor()) {
            // 먼저 일반 조회로 스냅샷을 만든 뒤 다른 트랜잭션에서 종료한다.
            assertThat(jdbc.queryForObject("SELECT status FROM handovers WHERE id = 1", String.class))
                    .isEqualTo("ACTIVE");
            assertThat(worker.submit(() -> jdbc.update(change)).get(10, TimeUnit.SECONDS)).isOne();
            assertThatThrownBy(() -> service.resolve(token))
                    .isInstanceOf(TaskLinkException.class).hasMessage("ACCESS_ENDED");
        } finally {
            clearCommittedFixtures();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE task_access_tokens SET revoked_at=UTC_TIMESTAMP() WHERE handover_task_id=1",
            "UPDATE task_access_tokens SET created_at=UTC_TIMESTAMP() - INTERVAL 2 DAY, "
                    + "expires_at=UTC_TIMESTAMP() - INTERVAL 1 DAY WHERE handover_task_id=1",
            "UPDATE handovers SET status='ENDED'",
            "UPDATE delegations SET status='REVOKED'",
            "UPDATE handover_tasks SET access_revoked_at=UTC_TIMESTAMP() WHERE id=1"
    })
    void identifiesDeniedLinkWithoutRestoringAnyAccess(String change) {
        var credential = credentialFor(1);
        long id = service.authorizeRequest(credential, PREVIEW).access().tokenId();
        assertThat(jdbc.update(change)).isOne();
        TestTransaction.flagForCommit();
        TestTransaction.end();
        try {
            assertThat(service.identifyForAccessLog(credential)).isEqualTo(id);
            TestTransaction.start();
            for (var action : new TaskLinkAction[]{ACCEPT, REJECT, PREVIEW}) {
                assertThatThrownBy(() -> service.precheckWrite(credential, action))
                        .isInstanceOf(TaskLinkException.class).hasMessage("ACCESS_ENDED");
            }
            for (var action : TaskLinkAction.values()) {
                assertThatThrownBy(() -> service.authorizeRequest(credential, action))
                        .isInstanceOf(TaskLinkException.class).hasMessage("ACCESS_ENDED");
            }
        } finally {
            clearCommittedFixtures();
        }
    }

    @Test
    void identifiesOnlyTheMatchingLinkWhileTaskAndTokenAreLocked() throws Exception {
        var first = credentialFor(1);
        var second = credentialFor(2);
        long firstId = service.authorizeRequest(first, PREVIEW).access().tokenId();
        long secondId = service.authorizeRequest(second, PREVIEW).access().tokenId();
        TestTransaction.flagForCommit();
        TestTransaction.end();
        var worker = Executors.newSingleThreadExecutor();
        try {
            TestTransaction.start();
            jdbc.queryForList("SELECT id FROM handover_tasks FOR UPDATE");
            jdbc.queryForList("SELECT id FROM task_access_tokens FOR UPDATE");
            // 다른 연결에서 잠금 해제를 기다리지 않고 식별해야 한다.
            assertThat(worker.submit(() -> service.identifyForAccessLog(first)).get(10, TimeUnit.SECONDS))
                    .isEqualTo(firstId);
            assertThat(worker.submit(() -> service.identifyForAccessLog(second)).get(10, TimeUnit.SECONDS))
                    .isEqualTo(secondId).isNotEqualTo(firstId);
            assertThatThrownBy(() -> service.authorizeRequest(first, READ_WORK))
                    .isInstanceOf(TaskLinkException.class).hasMessage("REQUEST_FORBIDDEN");
        } finally {
            if (TestTransaction.isActive()) {
                TestTransaction.end();
            }
            worker.close();
            clearCommittedFixtures();
        }
    }

    @Test
    void writePrecheckDoesNotBlockAConcurrentDecisionAndLockedCheckSeesIt() throws Exception {
        var credential = credentialFor(1);
        TestTransaction.flagForCommit();
        TestTransaction.end();
        var worker = Executors.newSingleThreadExecutor();
        try {
            TestTransaction.start();
            long id = service.precheckWrite(credential, ACCEPT);
            // 사전 검사에서 공유 잠금을 유지하면 다른 연결의 결정이 완료되지 못한다.
            assertThat(worker.submit(() -> jdbc.update(
                    "UPDATE handover_tasks SET status='REJECTED' WHERE id=1")).get(10, TimeUnit.SECONDS)).isOne();
            assertThatThrownBy(() -> service.authorizeRequest(credential, ACCEPT))
                    .isInstanceOf(TaskLinkException.class).hasMessage("REQUEST_DECIDED");
            var repeated = service.authorizeRequest(credential, REJECT);
            assertThat(repeated.repeatedDecision()).isTrue();
            assertThat(repeated.access().tokenId()).isEqualTo(id);
        } finally {
            if (TestTransaction.isActive()) {
                TestTransaction.end();
            }
            worker.close();
            clearCommittedFixtures();
        }
    }

    @Test
    void precheckRejectsShortenedShareDeadlineEvenForACompletedRetry() {
        var credential = credentialFor(1);
        jdbc.update("UPDATE handover_tasks SET status='COMPLETED', share_until=UTC_TIMESTAMP(6) WHERE id=1");
        assertThatThrownBy(() -> service.precheckWrite(credential, PREVIEW))
                .isInstanceOf(TaskLinkException.class).hasMessage("ACCESS_ENDED");
    }

    @Test
    void revokesOnlyTargetHandoverAndKeepsFirstTimestamp(@Autowired EndLinkRevoker links) {
        var first = service.issue(1, deadline);
        var second = service.issue(3, deadline);
        // 소유자별 활성 인계는 한 건이므로 별도 소유자의 인계로 격리한다.
        jdbc.update("""
                INSERT INTO handovers (id, public_id, owner_id, initiated_by, handover_type, situation)
                VALUES (2, 'ho_other', 99, 99, 'SELF', 'OTHER')
                """);
        jdbc.update("""
                INSERT INTO handover_recipients (id, handover_id, contact_id, recipient_name, recipient_phone_number)
                VALUES (30, 2, 30, 'other', 'dummy-other')
                """);
        jdbc.update("UPDATE handover_tasks SET handover_recipient_id = 30, task_template_id = 4 WHERE id = 2");
        var other = service.issue(2, deadline);
        jdbc.update("UPDATE handover_tasks SET status = 'COMPLETED' WHERE id = 3");
        jdbc.update("UPDATE handovers SET status = 'ENDED' WHERE id = 1");

        var endedAt = deadline.minusHours(23);
        links.revokeAll(1, endedAt);
        links.revokeAll(1, endedAt.plusSeconds(1));
        assertThat(jdbc.queryForList("SELECT revoked_at FROM task_access_tokens WHERE handover_task_id IN (1,3)",
                LocalDateTime.class)).containsExactly(endedAt, endedAt);
        assertThatThrownBy(() -> service.resolve(first.forDelivery())).hasMessage("ACCESS_ENDED");
        assertThatThrownBy(() -> service.resolve(second.forDelivery())).hasMessage("ACCESS_ENDED");
        assertThat(service.resolveTaskId(other.forDelivery())).isEqualTo(2);
    }

    private TaskLinkCredential credentialFor(long taskId) {
        var token = service.issue(taskId, deadline);
        return TaskLinkCredential.fromHeaders(Collections.enumeration(
                Collections.singletonList("Bearer " + token.forDelivery())));
    }

    private void clearCommittedFixtures() {
        if (TestTransaction.isActive()) {
            TestTransaction.end();
        }
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("DELETE FROM handover_recipients");
        jdbc.update("DELETE FROM handovers");
        jdbc.update("DELETE FROM delegations");
        jdbc.update("DELETE FROM task_templates");
        jdbc.update("DELETE FROM contacts");
        jdbc.update("DELETE FROM users");
    }

    private LocalDateTime revokedAt() {
        return jdbc.queryForObject("SELECT revoked_at FROM task_access_tokens WHERE handover_task_id = 1",
                LocalDateTime.class);
    }
}
