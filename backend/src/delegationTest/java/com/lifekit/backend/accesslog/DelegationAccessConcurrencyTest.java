package com.lifekit.backend.accesslog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DelegationAccessConcurrencyTest extends AccessConcurrencyFixture {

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
        String member = jwt.issue(participant(id, actor)).getTokenValue();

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
        mvc.perform(delete(path).header("Authorization", "Bearer " + jwt.issue("user_212").getTokenValue()))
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
                            .header("Authorization", "Bearer " + jwt.issue(participant(id, actor)).getTokenValue()))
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
}
