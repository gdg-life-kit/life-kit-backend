package com.lifekit.backend.ratelimit;

public final class RateLimitExceededException extends RuntimeException {

    public RateLimitExceededException() {
        super("잠시 후 다시 시도해 주세요.");
    }
}
