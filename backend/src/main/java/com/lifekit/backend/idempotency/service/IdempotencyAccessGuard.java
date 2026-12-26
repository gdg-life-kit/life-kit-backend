package com.lifekit.backend.idempotency.service;

import static com.lifekit.backend.idempotency.service.IdempotencyException.Code.*;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.OptionalLong;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class IdempotencyAccessGuard {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    IdempotencyAccessGuard(JdbcTemplate jdbc, ObjectProvider<Clock> clocks) {
        this.jdbc = jdbc;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    // 인증과 최초 실행 전 도메인 검사는 호출자가 맡는다. 여기서는 키 잠금을 얻은 시점의 접근 범위를 확인한다.
    void check(IdempotencyRequest request, OptionalLong result) {
        switch (request.operation) {
            case START -> result.ifPresent(id -> checkStart(request, id));
            case END -> result.ifPresent(id -> checkEnd(request, id));
            case PROGRESS -> checkProgress(request.actorId, result);
        }
    }

    private void checkStart(IdempotencyRequest request, long resultId) {
        var rows = jdbc.queryForList("""
                SELECT h.id FROM handovers h JOIN delegations d ON d.id = h.delegation_id
                WHERE h.id = ? AND h.status = 'ACTIVE' AND h.initiated_by = ?
                  AND d.public_id = ? AND d.status = 'ACTIVE'
                  AND d.owner_id = h.owner_id AND d.delegate_id = h.initiated_by
                FOR SHARE
                """, Long.class, resultId, request.actorId, request.resourceId);
        if (rows.isEmpty()) {
            throw new IdempotencyException(TASK_NOT_ALLOWED);
        }
    }

    // 종료한 대리인이 상세 조회 권한을 잃어도 HAND-05의 동일 키에는 종료 확인만 제공한다.
    private void checkEnd(IdempotencyRequest request, long resultId) {
        var rows = jdbc.queryForList("""
                SELECT id FROM handovers WHERE id = ? AND public_id = ? AND status = 'ENDED'
                  AND ended_by = ? AND ended_by IN (owner_id, initiated_by) FOR SHARE
                """, Long.class, resultId, request.resourceId, request.actorId);
        if (rows.isEmpty()) {
            throw new IdempotencyException(FORBIDDEN);
        }
    }

    private void checkProgress(long tokenId, OptionalLong result) {
        // 결과가 없는 경우에도 검사한다. 정리된 키를 다시 보내도 만료된 토큰으로 새 기록을 만들 수 없다.
        var rows = jdbc.query("""
                SELECT t.status, t.share_until, a.expires_at, p.id AS progress_id
                FROM task_access_tokens a
                JOIN handover_tasks t ON t.id = a.handover_task_id
                JOIN handover_recipients r ON r.id = t.handover_recipient_id
                JOIN handovers h ON h.id = r.handover_id
                LEFT JOIN delegations d ON d.id = h.delegation_id
                LEFT JOIN task_progress_logs p ON p.handover_task_id = t.id AND p.id = ?
                WHERE a.id = ? AND a.revoked_at IS NULL AND t.access_revoked_at IS NULL
                  AND h.status = 'ACTIVE'
                  AND ((h.delegation_id IS NULL AND h.initiated_by = h.owner_id)
                       OR (d.status = 'ACTIVE' AND d.owner_id = h.owner_id AND d.delegate_id = h.initiated_by))
                FOR UPDATE OF t FOR SHARE OF a, r, h, d, p
                """, (rs, index) -> {
            var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
            if (!now.isBefore(rs.getObject("share_until", LocalDateTime.class))
                    || !now.isBefore(rs.getObject("expires_at", LocalDateTime.class))) {
                throw new IdempotencyException(ACCESS_ENDED);
            }
            if (result.isPresent() && rs.getObject("progress_id") == null) {
                throw new IdempotencyException(REQUEST_FORBIDDEN);
            }
            return rs.getString("status");
        }, result.orElse(0), tokenId);
        if (rows.isEmpty()) {
            throw new IdempotencyException(ACCESS_ENDED);
        }
        switch (rows.getFirst()) {
            case "EXPIRED", "REVOKED" -> throw new IdempotencyException(ACCESS_ENDED);
            case "PENDING", "REJECTED" -> throw new IdempotencyException(REQUEST_FORBIDDEN);
            case "COMPLETED" -> {
                if (result.isEmpty()) {
                    throw new IdempotencyException(WORK_COMPLETED);
                }
            }
            case "ACCEPTED", "IN_PROGRESS" -> { /* 진행 기록을 작성할 수 있다. */ }
            default -> throw new IdempotencyException(REQUEST_FORBIDDEN);
        }
    }
}
