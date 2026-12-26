package com.lifekit.backend.handover.start.service;

@FunctionalInterface
public interface StartRateLimiter {
    // #46의 회원별 요청 제한은 멱등성 재시도도 한 번씩 집계한다.
    void check(long memberId);
}
