package com.lifekit.backend.auth.service;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import org.springframework.stereotype.Component;

/**
 * 단일 서버에서 로그인 성공과 실패를 모두 포함한 요청 횟수를 제한한다.
 * 휴대폰 번호별 분당 5회, 전체 분당 1000회를 허용한다.
 */
@Component
public class LoginRateLimiter {

    private static final int MAX_ATTEMPTS = 5;
    private static final int MAX_TOTAL_ATTEMPTS = 1000;
    private static final long WINDOW_NANOS =
            Duration.ofMinutes(1).toNanos();

    private final Map<String, Integer> attempts = new HashMap<>();
    private final LongSupplier nanoTime;

    private long windowStartedAt;
    private int totalAttempts;

    public LoginRateLimiter() {
        this(System::nanoTime);
    }

    LoginRateLimiter(LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
        this.windowStartedAt = nanoTime.getAsLong();
    }

    public synchronized void check(String key) {
        long now = nanoTime.getAsLong();

        if (now - windowStartedAt >= WINDOW_NANOS) {
            attempts.clear();
            totalAttempts = 0;
            windowStartedAt = now;
        }

        int count = attempts.getOrDefault(key, 0);

        if (count >= MAX_ATTEMPTS
                || totalAttempts >= MAX_TOTAL_ATTEMPTS) {

            throw new AuthException(
                    429,
                    "TOO_MANY_REQUESTS",
                    "잠시 후 다시 시도해 주세요.");
        }

        attempts.put(key, count + 1);
        totalAttempts++;
    }
}
