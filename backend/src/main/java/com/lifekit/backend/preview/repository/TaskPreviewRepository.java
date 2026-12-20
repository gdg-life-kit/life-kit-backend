package com.lifekit.backend.preview.repository;

import com.lifekit.backend.preview.service.PreviewException;
import java.time.LocalDateTime;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class TaskPreviewRepository {

    private final JdbcTemplate jdbc;

    public record Target(String requestId, String ownerName, String title, String status,
                         LocalDateTime shareUntil, LocalDateTime tokenExpiresAt) {
        @Override
        public String toString() {
            return "Target[redacted]";
        }
    }

    // #21의 종료·만료 처리와 잠금 순서를 맞춘다. 요청 본문에서 업무 ID를 받지 않는다.
    public Optional<Target> lockByToken(long tokenId) {
        var handovers = jdbc.queryForList("""
                SELECT id FROM handovers WHERE id = (
                    SELECT r.handover_id FROM task_access_tokens a
                    JOIN handover_tasks t ON t.id = a.handover_task_id
                    JOIN handover_recipients r ON r.id = t.handover_recipient_id
                    WHERE a.id = ?
                ) FOR SHARE
                """, Long.class, tokenId);
        if (handovers.isEmpty()) {
            throw new PreviewException(PreviewException.Code.INVALID_LINK);
        }

        // 잠금 대기 중 변경된 권한과 응답 상태를 다시 읽는다. 이름은 인계 실행자가 아닌 소유자 기준이다.
        return jdbc.query("""
                SELECT t.public_id, u.name, t.title, t.status, t.share_until, a.expires_at
                FROM handover_tasks t
                JOIN task_access_tokens a ON a.handover_task_id = t.id
                JOIN handover_recipients r ON r.id = t.handover_recipient_id
                JOIN handovers h ON h.id = r.handover_id
                JOIN users u ON u.id = h.owner_id
                LEFT JOIN delegations d ON d.id = h.delegation_id
                WHERE a.id = ? AND h.id = ? AND h.status = 'ACTIVE'
                  AND a.revoked_at IS NULL AND t.access_revoked_at IS NULL
                  AND ((h.delegation_id IS NULL AND h.initiated_by = h.owner_id)
                       OR (d.status = 'ACTIVE' AND d.owner_id = h.owner_id AND d.delegate_id = h.initiated_by))
                FOR SHARE
                """, (rs, row) -> new Target(rs.getString("public_id"), rs.getString("name"),
                rs.getString("title"), rs.getString("status"),
                rs.getObject("share_until", LocalDateTime.class), rs.getObject("expires_at", LocalDateTime.class)),
                tokenId, handovers.getFirst()).stream().findFirst();
    }
}
