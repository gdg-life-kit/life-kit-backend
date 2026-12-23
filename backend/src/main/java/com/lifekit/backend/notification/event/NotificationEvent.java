package com.lifekit.backend.notification.event;

import java.time.LocalDateTime;

// 다른 도메인에서 전달하는 내부 식별자만 사용한다. 수신자와 이동 대상은 저장 시점에 조회한다.
public sealed interface NotificationEvent {
    record DelegationInvited(long delegationId) implements NotificationEvent {}
    // DEL-03 선인증 수락 또는 DEL-06 본인 인증으로 ACTIVE가 된 트랜잭션에서 발행한다.
    // PENDING_VERIFICATION에서는 발행하지 않는다. 대기 중 무시한 이벤트는 나중에 자동 재생되지 않는다.
    record DelegationAccepted(long delegationId) implements NotificationEvent {}
    record DelegationRejected(long delegationId) implements NotificationEvent {}
    record TaskRejected(long handoverTaskId) implements NotificationEvent {}
    record ExpiringSoon(long taskTemplateId, LocalDateTime shareUntilUtc) implements NotificationEvent {}
}
