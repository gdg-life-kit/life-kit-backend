package com.lifekit.backend.handover.end.service;

import java.time.LocalDateTime;

@FunctionalInterface
public interface EndSmsStopper {
    // #32의 대기·재시도 대상만 중단한다. 외부 문자 발송 API는 호출하지 않는다.
    void stopPending(long handoverId, LocalDateTime now);
}
