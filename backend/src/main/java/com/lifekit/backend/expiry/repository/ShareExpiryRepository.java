package com.lifekit.backend.expiry.repository;

import com.lifekit.backend.expiry.service.ShareExpiryPolicy;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ShareExpiryRepository {

    private final JdbcTemplate jdbc;

    public ShareExpiryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // 후보 조회는 잠그지 않는다. 이전 실행에서 놓친 업무도 기한의 하한 없이 다시 찾는다.
    public List<Long> expiredTaskIds(ShareExpiryPolicy policy, long afterId, int limit) {
        return jdbc.queryForList("""
                SELECT t.id FROM handover_tasks t
                JOIN handover_recipients r ON r.id = t.handover_recipient_id
                JOIN handovers h ON h.id = r.handover_id
                WHERE t.id > ? AND t.share_until <= ? AND t.access_revoked_at IS NULL
                  AND h.status = 'ACTIVE'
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
    public void expireIfDue(long taskId, LocalDateTime now) {
        jdbc.update("""
                UPDATE handover_tasks
                SET status = CASE WHEN status IN ('PENDING', 'ACCEPTED', 'IN_PROGRESS')
                                  THEN 'EXPIRED' ELSE status END,
                    access_revoked_at = ?, updated_at = ?, version = version + 1
                WHERE id = ? AND share_until <= ? AND access_revoked_at IS NULL
                """, now, now, taskId, now);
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
