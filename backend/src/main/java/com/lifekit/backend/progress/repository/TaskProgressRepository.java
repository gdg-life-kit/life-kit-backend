package com.lifekit.backend.progress.repository;

import com.lifekit.backend.progress.dto.ProgressRequest;
import com.lifekit.backend.progress.dto.WorkResponse;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class TaskProgressRepository {

    private final JdbcTemplate jdbc;

    public record Target(long id, String requestId, String title, String status,
                         LocalDateTime shareUntil, LocalDateTime tokenExpiresAt) {
        @Override
        public String toString() {
            return "Target[status=" + status + "]";
        }
    }

    // #21 종료 처리와 같은 순서로 인계를 먼저 잠근 뒤, 토큰에 연결된 한 업무만 직렬화한다.
    public Optional<Target> lockTarget(long tokenId) {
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
        return jdbc.query("""
                SELECT t.id, t.public_id, t.title, t.status, t.share_until, a.expires_at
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
                """, (rs, row) -> new Target(rs.getLong("id"), rs.getString("public_id"), rs.getString("title"),
                rs.getString("status"), rs.getObject("share_until", LocalDateTime.class),
                rs.getObject("expires_at", LocalDateTime.class)), tokenId, handovers.getFirst()).stream().findFirst();
    }

    // #21 병합 전 HandoverTask.record의 상태 전이를 반영한다. 기록 저장 실패 시 상태 변경도 롤백한다.
    public long append(Target target, ProgressRequest request, WorkResponse.Status next, LocalDateTime now) {
        int changed = jdbc.update("""
                UPDATE handover_tasks SET status = ?, updated_at = ?, version = version + 1,
                    completed_at = CASE WHEN ? = 'COMPLETED' THEN ? ELSE completed_at END
                WHERE id = ? AND status = ? AND status IN ('ACCEPTED', 'IN_PROGRESS')
                  AND access_revoked_at IS NULL AND share_until > ?
                """, next.name(), now, next.name(), now, target.id(), target.status(), now);
        if (changed != 1) {
            throw new IllegalStateException("진행 상태를 변경할 수 없습니다.");
        }
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO task_progress_logs
                    (handover_task_id, record_type, content, previous_status, changed_status, created_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, target.id());
            statement.setString(2, request.type().name());
            statement.setString(3, request.note());
            statement.setString(4, target.status());
            statement.setString(5, next.name());
            statement.setObject(6, now);
            return statement;
        }, keys);
        return keys.getKey().longValue();
    }

    public record SavedEntry(long id, WorkResponse.Entry entry) {}

    // 일반 스냅샷 조회는 잠금 대기 중 커밋된 앞선 기록을 빠뜨릴 수 있다.
    public List<SavedEntry> records(long taskId) {
        return jdbc.query("""
                SELECT id, record_type, content, created_at FROM task_progress_logs
                WHERE handover_task_id = ? ORDER BY created_at, id FOR SHARE
                """, (rs, row) -> new SavedEntry(rs.getLong("id"), new WorkResponse.Entry(
                ProgressRequest.Type.valueOf(rs.getString("record_type")), rs.getString("content"),
                rs.getObject("created_at", LocalDateTime.class).atOffset(ZoneOffset.UTC)
                        .withOffsetSameInstant(ZoneOffset.ofHours(9)))), taskId);
    }
}
