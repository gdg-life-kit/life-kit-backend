package com.lifekit.backend.progress.service;

public interface ProgressRateLimiter {

    // #46의 요청별 제한을 사용하고 초과 시 TOO_MANY_REQUESTS로 변환한다.
    void checkTaskLink(long tokenId);

    void checkInvalidLink();
}
