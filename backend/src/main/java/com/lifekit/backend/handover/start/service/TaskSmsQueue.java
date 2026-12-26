package com.lifekit.backend.handover.start.service;

@FunctionalInterface
public interface TaskSmsQueue {
    // #32의 TASK_REQUEST 예약만 같은 트랜잭션에 저장한다. 토큰 발급과 외부 발송은 커밋 후 진행한다.
    void enqueue(long handoverTaskId, String phone);
}
