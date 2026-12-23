package com.lifekit.backend.notification.repository;

import com.lifekit.backend.notification.entity.Notification;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

// #20, #21, #31, #32의 엔티티를 복제하지 않고 알림에 필요한 참조만 조회한다.
// 이전 상태에서 발행된 이벤트가 늦게 도착해도 현재 상태에 맞지 않으면 저장하지 않는다.
public interface NotificationSourceRepository extends Repository<Notification, Long> {

    void flush();

    @Query(value = """
            SELECT CASE WHEN d.status = 'PENDING' THEN d.delegate_id ELSE d.owner_id END
            FROM delegations d WHERE d.id = :id AND d.status = :status FOR SHARE
            """, nativeQuery = true)
    Optional<Long> delegationRecipient(long id, String status);

    interface TaskTarget {
        long getOwnerId();
        long getHandoverId();
        long getTaskId();
    }

    // 수신 설정이 없는 회원은 ERD 기본값인 수신 허용으로 처리한다.
    String TASK_TARGET = """
            SELECT h.owner_id AS ownerId, h.id AS handoverId, t.task_template_id AS taskId
            FROM handover_tasks t
            JOIN handover_recipients r ON r.id = t.handover_recipient_id
            JOIN handovers h ON h.id = r.handover_id
            LEFT JOIN notification_settings n ON n.user_id = h.owner_id
            """;

    @Query(value = TASK_TARGET + """
            WHERE t.id = :taskId AND t.status = 'REJECTED'
              AND COALESCE(n.handover_enabled, TRUE) FOR SHARE
            """, nativeQuery = true)
    Optional<TaskTarget> rejectedTask(long taskId);

    // 발송 전 권한 상실로 중단한 건과 제공자의 접수 여부가 불분명한 건은 실패 알림에서 제외한다.
    @Query(value = TASK_TARGET + """
            JOIN sms_messages m ON m.handover_task_id = t.id
            WHERE m.id = :messageId AND t.id = :taskId AND m.status = 'FAILED'
              AND m.stop_reason IS NULL AND m.failure_code IN ('PERMANENT', 'TEMPORARY')
              AND COALESCE(n.handover_enabled, TRUE) FOR SHARE
            """, nativeQuery = true)
    Optional<TaskTarget> failedDelivery(long messageId, long taskId);

    @Query(value = """
            SELECT t.user_id FROM task_templates t
            JOIN task_share_settings s ON s.task_template_id = t.id
            LEFT JOIN notification_settings n ON n.user_id = t.user_id
            WHERE t.id = :taskId AND s.share_until = :deadline AND t.deleted_at IS NULL
              AND s.expiry_notified_at IS NULL AND COALESCE(n.expiry_enabled, TRUE) FOR SHARE
            """, nativeQuery = true)
    Optional<Long> expiryRecipient(long taskId, LocalDateTime deadline);
}
