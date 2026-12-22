package com.lifekit.backend.notification.service;

import com.lifekit.backend.expiry.service.ExpiryReminderWriter;
import com.lifekit.backend.notification.entity.NotificationType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NotificationExpiryReminderWriter implements ExpiryReminderWriter {

    private final NotificationService notifications;

    // #42가 잠금 후 수신 설정과 기한을 확인한다. 알림과 예고 시각은 반드시 함께 커밋한다.
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void saveOnce(String eventKey, long ownerId, long taskTemplateId, String message) {
        notifications.create(eventKey, ownerId, NotificationType.EXPIRING_SOON,
                "공유 기한 만료 예정", message, null, null, taskTemplateId);
    }
}
