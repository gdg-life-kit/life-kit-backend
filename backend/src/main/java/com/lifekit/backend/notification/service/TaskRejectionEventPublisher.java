package com.lifekit.backend.notification.service;

import com.lifekit.backend.decision.service.TaskRejectionNotifier;
import com.lifekit.backend.notification.event.NotificationEvent.TaskRejected;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TaskRejectionEventPublisher implements TaskRejectionNotifier {

    private final ApplicationEventPublisher events;

    // #48의 최초 거절과 같은 트랜잭션에서 처리해 알림 저장 실패 시 업무 변경도 롤백한다.
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void notifyOwner(long handoverTaskId) {
        events.publishEvent(new TaskRejected(handoverTaskId));
    }
}
