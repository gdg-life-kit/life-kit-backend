package com.lifekit.backend.decision.service;

// #27 연동 시 같은 트랜잭션에서 NotificationEvent.TaskRejected를 발행한다.
// 수신자와 이동 대상은 알림 서비스가 업무 ID로 조회한다.
@FunctionalInterface
public interface TaskRejectionNotifier {
    void notifyOwner(long handoverTaskId);
}
