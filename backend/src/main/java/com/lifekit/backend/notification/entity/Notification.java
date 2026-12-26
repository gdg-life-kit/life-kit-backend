package com.lifekit.backend.notification.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "notifications")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Notification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "public_id", nullable = false, unique = true, length = 64)
    private String publicId;

    @Column(name = "user_id", nullable = false)
    private long userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "notification_type", nullable = false, length = 30)
    private NotificationType type;

    @Column(nullable = false, length = 100)
    private String title;

    @Column(nullable = false, length = 200)
    private String message;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "is_read", nullable = false)
    private boolean read;

    @Column(name = "event_key", nullable = false, length = 128, updatable = false)
    private String eventKey;

    private Long delegationId;
    private Long handoverId;
    private Long taskTemplateId;

    public Notification(String eventKey, long userId, NotificationType type, String title, String message,
                        Long delegationId, Long handoverId, Long taskTemplateId, LocalDateTime createdAt) {
        this.type = Objects.requireNonNull(type);
        if (userId <= 0 || invalidId(delegationId) || invalidId(handoverId) || invalidId(taskTemplateId)) {
            throw new IllegalArgumentException("잘못된 알림 참조 ID입니다.");
        }
        // 지정 요청과 결과 알림은 DEL-05 상세 화면으로 이동할 수 있어야 한다.
        if (type.requiresDelegation() && delegationId == null) {
            throw new IllegalArgumentException("대리인 지정 알림에는 연결 ID가 필요합니다.");
        }
        if (type == NotificationType.TASK_REJECTED && handoverId == null) {
            throw new IllegalArgumentException("업무 거절 알림에는 인계 ID가 필요합니다.");
        }
        if (type == NotificationType.EXPIRING_SOON && taskTemplateId == null) {
            throw new IllegalArgumentException("만료 예정 알림에는 업무 ID가 필요합니다.");
        }
        if (eventKey == null || !eventKey.matches("[A-Za-z0-9:._-]{1,128}")) {
            throw new IllegalArgumentException("알림 이벤트 키가 올바르지 않습니다.");
        }
        this.eventKey = eventKey;
        this.publicId = "nt_" + UUID.randomUUID();
        this.userId = userId;
        this.title = validateText(title, 100);
        this.message = validateText(message, 200);
        this.createdAt = Objects.requireNonNull(createdAt);
        this.delegationId = delegationId;
        this.handoverId = handoverId;
        this.taskTemplateId = taskTemplateId;
    }

    private static boolean invalidId(Long id) {
        return id != null && id <= 0;
    }

    private static String validateText(String text, int limit) {
        if (text == null || text.isBlank() || text.codePointCount(0, text.length()) > limit) {
            throw new IllegalArgumentException("알림 문구가 비어 있거나 허용 길이를 초과했습니다.");
        }
        return text;
    }
}
