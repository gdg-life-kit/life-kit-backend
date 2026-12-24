package com.lifekit.backend.handover.end.repository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class HandoverEndRepository {

    private final JdbcTemplate jdbc;

    public record Target(long id, long ownerId, long initiatedBy, Long delegationId,
                         String status, Long endedBy, LocalDateTime endedAt) {}

    // DEL-04는 연결을 먼저 잠근다. HAND-05도 같은 순서로 접근해 대리인 종료와 해제의 교착을 막는다.
    public void lockConnection(String publicId) {
        jdbc.queryForList("""
                SELECT id FROM delegations
                WHERE id = (SELECT delegation_id FROM handovers WHERE public_id = ?) FOR SHARE
                """, Long.class, publicId);
    }

    public Optional<String> lockActiveForDelegation(long owner, long delegate, long delegation) {
        // 일반 조회의 이전 스냅샷을 피하고 현재 활성 인계를 소유자 고유 인덱스로 한정한다.
        return jdbc.queryForList("""
                SELECT public_id FROM handovers
                WHERE active_owner_id = ? AND initiated_by = ? AND delegation_id = ? FOR UPDATE
                """, String.class, owner, delegate, delegation).stream().findFirst();
    }

    public Optional<Target> lock(String publicId) {
        return jdbc.query("""
                SELECT id, owner_id, initiated_by, delegation_id, status, ended_by, ended_at
                FROM handovers WHERE public_id = ? FOR UPDATE
                """, (rs, row) -> new Target(rs.getLong("id"), rs.getLong("owner_id"),
                rs.getLong("initiated_by"), rs.getObject("delegation_id", Long.class),
                rs.getString("status"), rs.getObject("ended_by", Long.class),
                rs.getObject("ended_at", LocalDateTime.class)), publicId).stream().findFirst();
    }

    public boolean hasActiveConnection(Target target, long actor) {
        return target.delegationId() != null && actor == target.initiatedBy()
                && !jdbc.queryForList("""
                        SELECT id FROM delegations
                        WHERE id = ? AND owner_id = ? AND delegate_id = ? AND status = 'ACTIVE'
                        FOR SHARE
                        """, Long.class, target.delegationId(), target.ownerId(), actor).isEmpty();
    }

    public void lockTasks(long handoverId) {
        jdbc.queryForList("""
                SELECT t.id FROM handover_recipients r
                JOIN handover_tasks t ON t.handover_recipient_id = r.id
                WHERE r.handover_id = ? ORDER BY t.id FOR UPDATE OF t
                """, Long.class, handoverId);
    }

    public void end(long handoverId, long actor, LocalDateTime now) {
        int changed = jdbc.update("""
                UPDATE handovers SET status = 'ENDED', ended_by = ?, ended_at = ?
                WHERE id = ? AND status = 'ACTIVE'
                """, actor, now, handoverId);
        if (changed != 1) {
            throw new IllegalStateException("Unexpected handover state");
        }

        // #21 revokeAccess와 동일하게 최초 종료 사유와 최종 응답을 보존한다.
        jdbc.update("""
                UPDATE handover_tasks t JOIN handover_recipients r ON r.id = t.handover_recipient_id
                SET t.status = CASE
                        WHEN t.status IN ('COMPLETED','REJECTED','EXPIRED','REVOKED') THEN t.status
                        WHEN t.share_until <= ? THEN 'EXPIRED' ELSE 'REVOKED' END,
                    t.access_revoked_at = ?, t.updated_at = ?, t.version = t.version + 1
                WHERE r.handover_id = ? AND t.access_revoked_at IS NULL
                """, now, now, now, handoverId);
    }

    private record Setting(long templateId, String publicId, LocalDateTime shareUntil) {}

    public List<String> clearUsedSettings(Target target, LocalDateTime now) {
        // 사본의 기한과 현재 설정이 일치할 때만 원본을 초기화한다. 인계 이력의 share_until은 보존한다.
        var settings = jdbc.query("""
                SELECT p.id, p.public_id, s.share_until
                FROM handover_recipients r
                JOIN handover_tasks t ON t.handover_recipient_id = r.id
                JOIN task_templates p ON p.id = t.task_template_id AND p.user_id = ?
                JOIN task_share_settings s ON s.task_template_id = p.id AND s.share_until = t.share_until
                WHERE r.handover_id = ? ORDER BY p.id FOR UPDATE OF s FOR SHARE OF p
                """, (rs, row) -> new Setting(rs.getLong("id"), rs.getString("public_id"),
                rs.getObject("share_until", LocalDateTime.class)), target.ownerId(), target.id());

        List<String> cleared = new ArrayList<>();
        for (var setting : settings) {
            int changed = jdbc.update("""
                    UPDATE task_share_settings SET share_until = NULL, expiry_notified_at = NULL, updated_at = ?
                    WHERE task_template_id = ? AND share_until = ?
                    """, now, setting.templateId(), setting.shareUntil());
            if (changed == 1) {
                cleared.add(setting.publicId());
            }
        }
        return cleared;
    }
}
