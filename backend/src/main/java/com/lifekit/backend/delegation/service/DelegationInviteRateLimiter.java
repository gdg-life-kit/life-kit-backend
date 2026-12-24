package com.lifekit.backend.delegation.service;

import com.lifekit.backend.auth.service.AuthException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

@Component
public class DelegationInviteRateLimiter {

    private static final int MAX_REQUESTS_PER_MEMBER = 5;
    private static final long WINDOW_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final Map<Long, Integer> attempts = new HashMap<>();

    private long windowStartedAt = System.nanoTime();

    public synchronized void check(Long memberId) {
        long now = System.nanoTime();

        if (now - windowStartedAt >= WINDOW_NANOS) {
            attempts.clear();
            windowStartedAt = now;
        }

        int count = attempts.getOrDefault(memberId, 0);

        if (count >= MAX_REQUESTS_PER_MEMBER) {
            throw new AuthException(
                    429, "TOO_MANY_REQUESTS", "잠시 후 다시 시도해 주세요.");
        }

        attempts.put(memberId, count + 1);
    }
}
