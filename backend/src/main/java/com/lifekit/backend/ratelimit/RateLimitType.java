package com.lifekit.backend.ratelimit;

// API v0.3에서 429를 정의한 인계·문자 링크 요청만 집계한다.
public enum RateLimitType {
    HAND_02(5), LINK_01(30), LINK_02(10), LINK_04(20), INVALID_LINK(30);

    final int defaultLimit;

    RateLimitType(int defaultLimit) {
        this.defaultLimit = defaultLimit;
    }
}
