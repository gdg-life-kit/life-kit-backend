package com.lifekit.backend.decision.repository;

import com.lifekit.backend.decision.dto.DecisionResponse.Status;
import java.time.LocalDateTime;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class TaskDecisionRepository {

    private final JdbcTemplate jdbc;

    public record Target(long taskId, String requestId, String status,
                         LocalDateTime shareUntil, LocalDateTime tokenExpiresAt) {}

    // #21의 종료·만료 처리와 잠금 순서를 맞춘다. 요청 본문에서 업무 ID를 받지 않는다.
    public Optional<Target> lockByToken(long tokenId) {
        var handovers = jdbc.queryForList("""
                SELECT id FROM handovers WHERE status = 'ACTIVE' AND id = (
                    SELECT r.handover_id FROM task_access_tokens a
                    JOIN handover_tasks t ON t.id = a.handover_task_id
                    JOIN handover_recipients r ON r.id = t.handover_recipient_id
                    WHERE a.id = ?
                ) FOR SHARE
                """, Long.class, tokenId);
        if (handovers.isEmpty()) {
            return Optional.empty();
        }

        // 같은 업무의 응답은 직렬화한다. 대기 중 토큰 회수나 대리인 연결 해제가 확정될 수 있어 다시 읽는다.
        return jdbc.query("""
                SELECT t.id, t.public_id, t.status, t.share_until, a.expires_at
                FROM handover_tasks t
                JOIN task_access_tokens a ON a.handover_task_id = t.id
                JOIN handover_recipients r ON r.id = t.handover_recipient_id
                JOIN handovers h ON h.id = r.handover_id
                LEFT JOIN delegations d ON d.id = h.delegation_id
                WHERE a.id = ? AND h.id = ? AND h.status = 'ACTIVE'
                  AND a.revoked_at IS NULL AND t.access_revoked_at IS NULL
                  AND ((h.delegation_id IS NULL AND h.initiated_by = h.owner_id)
                       OR (d.status = 'ACTIVE' AND d.owner_id = h.owner_id AND d.delegate_id = h.initiated_by))
                FOR UPDATE OF t FOR SHARE OF a, r, h, d
                """, (rs, row) -> new Target(rs.getLong("id"), rs.getString("public_id"), rs.getString("status"),
                rs.getObject("share_until", LocalDateTime.class), rs.getObject("expires_at", LocalDateTime.class)),
                tokenId, handovers.getFirst()).stream().findFirst();
    }

    // #21 병합 전 HandoverTask.accept/reject와 동일한 변경만 적용한다. 발송 상태는 변경하지 않는다.
    public void saveFirstDecision(long taskId, Status decision, LocalDateTime now) {
        int changed = jdbc.update("""
                UPDATE handover_tasks
                SET status = ?, accepted_at = ?, rejected_at = ?, rejection_reason = NULL,
                    updated_at = ?, version = version + 1
                WHERE id = ? AND status = 'PENDING' AND access_revoked_at IS NULL AND share_until > ?
                """, decision.name(), decision == Status.ACCEPTED ? now : null,
                decision == Status.REJECTED ? now : null, now, taskId, now);
        if (changed != 1) {
            throw new IllegalStateException("잠근 업무의 응답을 저장할 수 없습니다.");
        }
    }
}
