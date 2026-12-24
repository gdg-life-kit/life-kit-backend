package com.lifekit.backend.expiry.repository;

import com.lifekit.backend.expiry.service.ShareExpiryPolicy;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ShareExpiryRepository {

    private final JdbcTemplate jdbc;

    public ShareExpiryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // 만료 후 접수 조회로 생긴 재시도와 이전 버전에서 회수하지 못한 토큰도 재처리한다.
    // 후보 조회는 잠그지 않는다. 이전 실행에서 놓친 업무도 기한의 하한 없이 다시 찾는다.
    public List<Long> expiredTaskIds(ShareExpiryPolicy policy, long afterId, int limit) {
        return jdbc.queryForList("""
                SELECT t.id FROM handover_tasks t
                JOIN handover_recipients r ON r.id = t.handover_recipient_id
                JOIN handovers h ON h.id = r.handover_id
                WHERE t.id > ? AND t.share_until <= ? AND h.status = 'ACTIVE'
                  AND (t.access_revoked_at IS NULL
                       OR EXISTS (SELECT 1 FROM task_access_tokens a
                                  WHERE a.handover_task_id = t.id AND a.revoked_at IS NULL)
                       OR EXISTS (SELECT 1 FROM sms_messages m
                                  WHERE m.handover_task_id = t.id AND m.message_type = 'TASK_REQUEST'
                                    AND m.status = 'QUEUED' AND m.next_retry_at IS NOT NULL))
                ORDER BY t.id LIMIT ?
                """, Long.class, afterId, policy.nowUtc(), limit);
    }

    // #21의 인계 종료와 동일하게 인계를 먼저 잠근다. 종료가 먼저 끝났다면 업무를 건드리지 않는다.
    public boolean lockActiveHandover(long taskId) {
        return !jdbc.queryForList("""
                SELECT id FROM handovers WHERE status = 'ACTIVE' AND id = (
                    SELECT r.handover_id FROM handover_recipients r
                    JOIN handover_tasks t ON t.handover_recipient_id = r.id WHERE t.id = ?
                ) FOR UPDATE
                """, Long.class, taskId).isEmpty();
    }

    // #21 병합 전 HandoverTask.expire와 같은 전이만 수행한다. JPA 변경과 충돌하지 않게 version도 올린다.
    @Transactional
    public void expireIfDue(long taskId, LocalDateTime now) {
        int changed = jdbc.update("""
                UPDATE handover_tasks
                SET status = CASE WHEN status IN ('PENDING', 'ACCEPTED', 'IN_PROGRESS')
                                  THEN 'EXPIRED' ELSE status END,
                    access_revoked_at = ?, updated_at = ?, version = version + 1
                WHERE id = ? AND share_until <= ? AND access_revoked_at IS NULL
                """, now, now, taskId, now);

        // 재처리라면 현재 기한을 잠금 안에서 확인한다. 연장된 업무의 링크나 예약을 건드리지 않는다.
        if (changed == 0 && jdbc.queryForList("""
                SELECT id FROM handover_tasks
                WHERE id = ? AND share_until <= ? AND access_revoked_at IS NOT NULL FOR UPDATE
                """, Long.class, taskId, now).isEmpty()) {
            return;
        }

        // #29의 최초 회수 시각을 보존한다. 이후 예약 중단이 실패하면 업무와 토큰도 함께 롤백한다.
        jdbc.update("""
                UPDATE task_access_tokens SET revoked_at = ?
                WHERE handover_task_id = ? AND revoked_at IS NULL
                """, now, taskId);

        // #32의 선점·접수 미확정 건은 next_retry_at이 없다. 발송 이력과 접수 조회를 유지한다.
        jdbc.update("""
                UPDATE sms_messages
                SET status = 'FAILED', stop_reason = 'SHARE_EXPIRED', failure_code = NULL,
                    next_retry_at = NULL, version = version + 1
                WHERE handover_task_id = ? AND message_type = 'TASK_REQUEST'
                  AND status = 'QUEUED' AND next_retry_at IS NOT NULL
                """, taskId);
    }

    public List<Long> reminderSettingIds(ShareExpiryPolicy policy, long afterId, int limit) {
        return jdbc.queryForList("""
                SELECT s.id FROM task_share_settings s
                JOIN task_templates t ON t.id = s.task_template_id
                LEFT JOIN notification_settings n ON n.user_id = t.user_id
                WHERE s.id > ? AND s.share_until > ? AND s.share_until <= ?
                  AND s.expiry_notified_at IS NULL AND t.deleted_at IS NULL
                  AND COALESCE(n.expiry_enabled, TRUE)
                ORDER BY s.id LIMIT ?
                """, Long.class, afterId, policy.nowUtc(), policy.reminderLimitUtc(), limit);
    }

    public record Reminder(long ownerId, long taskId, LocalDateTime deadline, LocalDateTime notifiedAt,
                           boolean deleted, boolean enabled) {}

    // 수신 설정 행이 없으면 ERD의 기본값을 따른다. 변경된 기한과 수신 여부를 잠금 후 다시 판정한다.
    public Optional<Reminder> lockReminder(long settingId) {
        return jdbc.query("""
                SELECT t.user_id, t.id, s.share_until, s.expiry_notified_at,
                       t.deleted_at IS NOT NULL AS deleted, COALESCE(n.expiry_enabled, TRUE) AS enabled
                FROM task_share_settings s
                JOIN task_templates t ON t.id = s.task_template_id
                LEFT JOIN notification_settings n ON n.user_id = t.user_id
                WHERE s.id = ? FOR UPDATE
                """, (rs, row) -> new Reminder(rs.getLong("user_id"), rs.getLong("id"),
                rs.getObject("share_until", LocalDateTime.class), rs.getObject("expiry_notified_at", LocalDateTime.class),
                rs.getBoolean("deleted"), rs.getBoolean("enabled")), settingId).stream().findFirst();
    }

    public void markNotified(long settingId, LocalDateTime deadline, LocalDateTime now) {
        int updated = jdbc.update("""
                UPDATE task_share_settings SET expiry_notified_at = ?
                WHERE id = ? AND share_until = ? AND expiry_notified_at IS NULL
                """, now, settingId, deadline);
        if (updated != 1) {
            throw new IllegalStateException("공유 기한 알림 시각을 기록할 수 없습니다.");
        }
    }
}
