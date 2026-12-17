package com.lifekit.backend.auth.service;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class LoginRateLimiter {

    private static final int MAX_ATTEMPTS = 5;
    private static final int MAX_TOTAL_ATTEMPTS = 1000;
    private static final long WINDOW_NANOS =
            Duration.ofMinutes(1).toNanos();

    private final Map<String, Integer> attempts = new HashMap<>();

    private long windowStartedAt = System.nanoTime();
    private int totalAttempts;

    public synchronized void check(String phone) {
        long now = System.nanoTime();

        if (now - windowStartedAt >= WINDOW_NANOS) {
            attempts.clear();
            totalAttempts = 0;
            windowStartedAt = now;
        }

        int count = attempts.getOrDefault(phone, 0);

        if (count >= MAX_ATTEMPTS
                || totalAttempts >= MAX_TOTAL_ATTEMPTS) {

            throw new AuthException(
                    429,
                    "TOO_MANY_REQUESTS",
                    "잠시 후 다시 시도해 주세요.");
        }

        attempts.put(phone, count + 1);
        totalAttempts++;
    }
}
