package com.lifekit.backend.notification.service;

import static com.lifekit.backend.notification.entity.NotificationType.*;
import static com.lifekit.backend.notification.event.NotificationEvent.*;

import com.lifekit.backend.expiry.service.ExpiryReminderWriter;
import com.lifekit.backend.notification.entity.NotificationType;
import com.lifekit.backend.notification.event.NotificationEvent;
import com.lifekit.backend.notification.repository.NotificationSourceRepository;
import com.lifekit.backend.notification.repository.NotificationSourceRepository.TaskTarget;
import com.lifekit.backend.sms.service.SmsDeliveryFailed;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationEventHandler {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final NotificationSourceRepository sources;
    private final NotificationService notifications;
    private final ExpiryReminderWriter reminders;
    private final Clock clock;

    public NotificationEventHandler(NotificationSourceRepository sources, NotificationService notifications,
                                    ExpiryReminderWriter reminders, ObjectProvider<Clock> clocks) {
        this.sources = sources;
        this.notifications = notifications;
        this.reminders = reminders;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    // 동기 이벤트로 원본 변경과 알림을 함께 커밋한다. 저장 실패를 삼키면 재시도 시 알림이 누락된다.
    @EventListener
    @Transactional
    public void handle(NotificationEvent event) {
        switch (event) {
            case DelegationInvited e -> delegation(e.delegationId(), "PENDING", DELEGATION_INVITED,
                    "새로운 대리인 지정 요청", "비상 대리인 지정 요청이 도착했습니다.");
            case DelegationAccepted e -> delegation(e.delegationId(), "ACTIVE", DELEGATION_ACCEPTED,
                    "대리인 연결 완료", "상대방이 비상 대리인 지정 요청을 수락했습니다.");
            case DelegationRejected e -> delegation(e.delegationId(), "REJECTED", DELEGATION_REJECTED,
                    "대리인 지정 거절", "상대방이 비상 대리인 지정 요청을 거절했습니다.");
            case TaskRejected e -> sources.rejectedTask(e.handoverTaskId()).ifPresent(target ->
                    task(target, "rejected:" + e.handoverTaskId(), TASK_REJECTED,
                            "업무 요청 거절", "담당자가 업무 요청을 거절했습니다. 인계 현황을 확인해 주세요."));
            case ExpiringSoon e -> expiry(e);
        }
    }

    // #32의 최종 실패 이벤트를 직접 받는다. 같은 담당자라도 업무별 문자는 서로 다른 알림이다.
    @EventListener
    @Transactional
    public void onDeliveryFailed(SmsDeliveryFailed event) {
        // #32가 변경한 FAILED 상태를 같은 트랜잭션의 네이티브 조회 전에 DB에 반영한다.
        // 커밋은 발송 서비스가 담당하므로 알림 저장 실패 시 토큰 회수와 상태 변경도 롤백된다.
        sources.flush();
        sources.failedDelivery(event.messageId(), event.handoverTaskId()).ifPresent(target ->
                task(target, "sms:" + event.messageId(), DELIVERY_FAILED,
                        "문자 발송 실패", "담당자에게 업무 요청 문자를 보내지 못했습니다. 인계 현황을 확인해 주세요."));
    }

    private void delegation(long id, String status, NotificationType type, String title, String message) {
        // 지정 요청과 응답은 인계 수신 설정과 별개다. 유형이 달라지면 같은 연결에도 새 알림을 만든다.
        sources.delegationRecipient(id, status).ifPresent(recipient ->
                notifications.create("delegation:" + id, recipient, type, title, message, id, null, null));
    }

    private void task(TaskTarget target, String key, NotificationType type, String title, String message) {
        notifications.create(key, target.getOwnerId(), type, title, message,
                null, target.getHandoverId(), target.getTaskId());
    }

    private void expiry(ExpiringSoon event) {
        // 예고 기간과 알림 시각 기록은 #42에서 관리한다. 업무와 기한이 동일하면 재실행해도 키가 같다.
        var deadline = event.shareUntilUtc();
        if (deadline == null) {
            return;
        }
        sources.expiryRecipient(event.taskTemplateId(), deadline).ifPresent(owner -> {
            var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
            if (!now.isBefore(deadline)) {
                return;
            }
            var today = now.atOffset(ZoneOffset.UTC).atZoneSameInstant(SEOUL).toLocalDate();
            var lastDay = deadline.minusNanos(1).atOffset(ZoneOffset.UTC).atZoneSameInstant(SEOUL).toLocalDate();
            long days = ChronoUnit.DAYS.between(today, lastDay);
            String message = days == 0 ? "오늘 업무 공유가 종료됩니다." : "업무 공유 종료까지 " + days + "일 남았습니다.";
            reminders.saveOnce("expiry:" + event.taskTemplateId() + ":" + deadline, owner, event.taskTemplateId(), message);
        });
    }
}
