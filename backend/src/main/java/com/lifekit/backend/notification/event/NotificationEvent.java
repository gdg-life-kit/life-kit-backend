package com.lifekit.backend.notification.event;

import java.time.LocalDateTime;

// 다른 도메인에서 전달하는 내부 식별자만 사용한다. 수신자와 이동 대상은 저장 시점에 조회한다.
public sealed interface NotificationEvent {
    record DelegationInvited(long delegationId) implements NotificationEvent {}
    record DelegationAccepted(long delegationId) implements NotificationEvent {}
    record DelegationRejected(long delegationId) implements NotificationEvent {}
    record TaskRejected(long handoverTaskId) implements NotificationEvent {}
    record DeliveryFailed(long messageId, long handoverTaskId) implements NotificationEvent {}
    record ExpiringSoon(long taskTemplateId, LocalDateTime shareUntilUtc) implements NotificationEvent {}
}
