package com.lifekit.backend.work.repository;

import com.lifekit.backend.work.dto.WorkResponse.Entry;
import com.lifekit.backend.work.dto.WorkResponse.Type;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
@RequiredArgsConstructor
public class TaskWorkRepository {

    private final JdbcTemplate jdbc;

    public record Target(String requestId, String title, String status,
                         LocalDateTime shareUntil, LocalDateTime tokenExpiresAt) {
        @Override
        public String toString() {
            return "Target[redacted]";
        }
    }

    // #44가 열람 트랜잭션에서 식별한 업무와 토큰의 연결을 재확인하고 응답 구성까지 잠금을 유지한다.
    public Optional<Target> lockTarget(long tokenId, long taskId) {
        return jdbc.query("""
                SELECT t.public_id, t.title, t.status, t.share_until, a.expires_at
                FROM handover_tasks t
                JOIN task_access_tokens a ON a.handover_task_id = t.id
                JOIN handover_recipients r ON r.id = t.handover_recipient_id
                JOIN handovers h ON h.id = r.handover_id
                LEFT JOIN delegations d ON d.id = h.delegation_id
                WHERE a.id = ? AND t.id = ? AND h.status = 'ACTIVE'
                  AND a.revoked_at IS NULL AND t.access_revoked_at IS NULL
                  AND ((h.delegation_id IS NULL AND h.initiated_by = h.owner_id)
                       OR (d.status = 'ACTIVE' AND d.owner_id = h.owner_id AND d.delegate_id = h.initiated_by))
                FOR SHARE
                """, (rs, row) -> new Target(rs.getString("public_id"), rs.getString("title"), rs.getString("status"),
                rs.getObject("share_until", LocalDateTime.class), rs.getObject("expires_at", LocalDateTime.class)),
                tokenId, taskId).stream().findFirst();
    }

    public record Snapshot(long taskId, String uid, String labelCiphertext, String valueCiphertext) {
        @Override
        public String toString() {
            return "Snapshot[redacted]";
        }
    }

    // 원본 삭제 후에도 보존되는 snapshot_uid로 복호화한다. 생활 정보 원본 테이블은 읽지 않는다.
    public List<Snapshot> snapshots(long taskId) {
        return jdbc.query("""
                SELECT snapshot_uid, label_ciphertext, value_ciphertext
                FROM handover_task_fields WHERE handover_task_id = ?
                ORDER BY id FOR SHARE
                """, (rs, row) -> new Snapshot(taskId, rs.getString("snapshot_uid"),
                rs.getString("label_ciphertext"), rs.getString("value_ciphertext")), taskId);
    }

    public List<Entry> records(long taskId) {
        return jdbc.query("""
                SELECT record_type, content, created_at FROM task_progress_logs
                WHERE handover_task_id = ? ORDER BY created_at, id FOR SHARE
                """, (rs, row) -> new Entry(Type.valueOf(rs.getString("record_type")), rs.getString("content"),
                rs.getObject("created_at", LocalDateTime.class).atOffset(ZoneOffset.UTC)
                        .atZoneSameInstant(ZoneId.of("Asia/Seoul")).toOffsetDateTime()), taskId);
    }
}
