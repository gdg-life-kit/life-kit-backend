package com.lifekit.backend.notification.repository;

import com.lifekit.backend.notification.entity.Notification;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface NotificationRepository extends Repository<Notification, Long> {

    interface SettingsRow {
        int getHandoverEnabled();
        int getExpiryEnabled();
    }

    @Query(value = """
            SELECT handover_enabled + 0 AS handoverEnabled, expiry_enabled + 0 AS expiryEnabled
            FROM notification_settings WHERE user_id = :userId
            """, nativeQuery = true)
    java.util.Optional<SettingsRow> findSettings(long userId);

    // 최초 저장 요청이 겹치더라도 회원별로 한 행만 유지한다.
    @Modifying
    @Query(value = """
            INSERT INTO notification_settings (user_id, handover_enabled, expiry_enabled, updated_at)
            VALUES (:userId, :handover, :expiry, UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE handover_enabled = :handover, expiry_enabled = :expiry,
                                    updated_at = UTC_TIMESTAMP(6)
            """, nativeQuery = true)
    void saveSettings(long userId, boolean handover, boolean expiry);

    Notification save(Notification notification);

    // 최초 알림의 공개 ID, 문구, 읽음 상태를 유지한다. 동시 생성도 DB 유니크 키로 직렬화한다.
    @Modifying
    @Query(value = """
            INSERT INTO notifications (public_id, user_id, event_key, notification_type, title, message,
                                       delegation_id, handover_id, task_template_id, created_at)
            VALUES (:#{#item.publicId}, :#{#item.userId}, :#{#item.eventKey}, :#{#item.type.name()},
                    :#{#item.title}, :#{#item.message}, :#{#item.delegationId}, :#{#item.handoverId},
                    :#{#item.taskTemplateId}, :#{#item.createdAt})
            ON DUPLICATE KEY UPDATE id = id
            """, nativeQuery = true)
    void insertOnce(Notification item);

    @Query(value = """
            SELECT public_id FROM notifications
            WHERE user_id = :userId AND notification_type = :type AND event_key = :eventKey FOR UPDATE
            """, nativeQuery = true)
    java.util.Optional<String> findEventId(long userId, String type, String eventKey);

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
