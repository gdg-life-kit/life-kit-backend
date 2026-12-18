package com.lifekit.backend.notification.repository;

import com.lifekit.backend.notification.entity.Notification;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface NotificationRepository extends Repository<Notification, Long> {

    Notification save(Notification notification);

    interface InboxRow {
        String getNotificationId();
        String getType();
        String getTitle();
        String getMessage();
        LocalDateTime getCreatedAt();
        boolean getReadFlag();
        String getDelegationId();
        String getHandoverId();
        String getTaskId();
    }

    // 다른 도메인의 엔티티를 중복 정의하지 않고 목록 조회 시 공개 ID만 함께 가져온다.
    @Query(value = """
            SELECT n.public_id AS notificationId, n.notification_type AS type, n.title, n.message,
                   n.created_at AS createdAt, n.is_read AS readFlag, d.public_id AS delegationId,
                   h.public_id AS handoverId, t.public_id AS taskId
            FROM notifications n
            LEFT JOIN delegations d ON n.delegation_id = d.id
            LEFT JOIN handovers h ON n.handover_id = h.id
            LEFT JOIN task_templates t ON n.task_template_id = t.id
            WHERE n.user_id = :userId
            ORDER BY n.created_at DESC, n.id DESC
            """, nativeQuery = true)
    List<InboxRow> findInbox(long userId);

    @Modifying(flushAutomatically = true)
    @Query("""
            update Notification n set n.read = true
            where n.userId = :userId and n.publicId = :publicId and n.read = false
            """)
    int markUnreadAsRead(long userId, String publicId);

    boolean existsByUserIdAndPublicId(long userId, String publicId);
}
