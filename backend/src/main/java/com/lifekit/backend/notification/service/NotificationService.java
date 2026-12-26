package com.lifekit.backend.notification.service;

import com.lifekit.backend.notification.dto.NotificationSettings;
import com.lifekit.backend.notification.dto.Notifications;
import com.lifekit.backend.notification.entity.Notification;
import com.lifekit.backend.notification.entity.NotificationType;
import com.lifekit.backend.notification.repository.NotificationRepository;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.NoSuchElementException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class NotificationService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final NotificationRepository repository;

    // 발행자가 검증한 수신자와 참조 ID를 전달한다. 재시도에는 같은 키(예: 업무 ID와 공유 기한)를 사용한다.
    // 키와 문구에는 생활 정보 원문이나 문자 링크를 포함하지 않는다.
    public String create(String eventKey, long userId, NotificationType type, String title, String message,
                         Long delegationId, Long handoverId, Long taskTemplateId) {
        Notification notification = new Notification(eventKey, userId, type, title, message,
                delegationId, handoverId, taskTemplateId, LocalDateTime.now(ZoneOffset.UTC));
        repository.insertOnce(notification);
        return repository.findEventId(userId, type.name(), eventKey).orElseThrow();
    }

    // NOTI-01, 02의 userId는 인증된 회원의 내부 ID를 사용한다.
    @Transactional(readOnly = true)
    public Notifications inbox(long userId) {
        return new Notifications(repository.findInbox(userId).stream()
                .map(row -> new Notifications.Item(row.getNotificationId(), NotificationType.valueOf(row.getType()),
                        row.getTitle(), row.getMessage(),
                        row.getCreatedAt().atOffset(ZoneOffset.UTC).atZoneSameInstant(SEOUL).toOffsetDateTime(),
                        row.getReadFlag(), row.getDelegationId(), row.getHandoverId(), row.getTaskId()))
                .toList());
    }

    @Transactional(readOnly = true)
    public NotificationSettings settings(long userId) {
        return repository.findSettings(userId)
                .map(row -> new NotificationSettings(row.getHandoverEnabled() != 0, row.getExpiryEnabled() != 0))
                .orElse(NotificationSettings.DEFAULT);
    }

    public void saveSettings(long userId, NotificationSettings settings) {
        repository.saveSettings(userId, settings.handoverEnabled(), settings.expiryEnabled());
    }

    public void markRead(long userId, String notificationId) {
        // 동시에 읽어도 최초 요청만 변경한다. 이미 읽은 본인 알림은 그대로 성공 처리한다.
        if (repository.markUnreadAsRead(userId, notificationId) == 0
                && !repository.existsByUserIdAndPublicId(userId, notificationId)) {
            throw new NoSuchElementException("알림을 찾을 수 없습니다.");
        }
    }
}
