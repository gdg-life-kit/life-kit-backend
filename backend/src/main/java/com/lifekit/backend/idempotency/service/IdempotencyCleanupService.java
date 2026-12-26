package com.lifekit.backend.idempotency.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IdempotencyCleanupService {

    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final int retentionDays;
    private final int batchSize;

    public IdempotencyCleanupService(NamedParameterJdbcTemplate jdbc, ObjectProvider<Clock> clocks,
                                     @Value("${lifekit.idempotency.retention-days:30}") int retentionDays,
                                     @Value("${lifekit.idempotency.batch-size:100}") int batchSize) {
        if (retentionDays < 1 || batchSize < 1) {
            throw new IllegalArgumentException("멱등성 보관 일수와 처리 건수는 양수여야 합니다.");
        }
        this.jdbc = jdbc;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        this.retentionDays = retentionDays;
        this.batchSize = batchSize;
    }

    // HAND-02 재실행과 HAND-05 종료 확인 유실을 막기 위해 회원 키는 정리하지 않는다.
    // LINK-04도 토큰 만료 또는 회수 후 보관 기간이 지난 완료 건만 삭제한다.
    @Transactional
    public int deleteExpiredBatch() {
        var cutoff = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).minusDays(retentionDays);
        // 요청이 잠근 행은 기다리지 않고 다음 주기에 처리한다. 진행 기록과 토큰은 그대로 보존한다.
        var ids = jdbc.queryForList("""
                SELECT k.id FROM idempotency_keys k
                JOIN task_access_tokens a ON a.id = k.actor_id
                WHERE k.actor_type = 'TASK_LINK' AND k.created_at <= :cutoff
                  AND k.result_progress_log_id IS NOT NULL
                  AND (a.expires_at <= :cutoff OR a.revoked_at <= :cutoff)
                ORDER BY k.created_at, k.id LIMIT :batch
                FOR UPDATE OF k SKIP LOCKED FOR SHARE OF a SKIP LOCKED
                """, Map.of("cutoff", cutoff, "batch", batchSize), Long.class);
        if (ids.isEmpty()) {
            return 0;
        }
        return jdbc.update("DELETE FROM idempotency_keys WHERE id IN (:ids)", Map.of("ids", ids));
    }
}
