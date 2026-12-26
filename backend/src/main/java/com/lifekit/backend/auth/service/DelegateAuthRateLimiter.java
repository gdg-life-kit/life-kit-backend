package com.lifekit.backend.auth.service;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import org.springframework.stereotype.Component;

@Component
public class DelegateAuthRateLimiter {

    private static final int MAX_PHONE_ATTEMPTS = 5;
    private static final int MAX_IP_ATTEMPTS = 60;
    private static final int MAX_TOTAL_ATTEMPTS = 1000;
    private static final long WINDOW_NANOS =
            Duration.ofMinutes(1).toNanos();

    private final Map<String, Integer> phoneAttempts = new HashMap<>();
    private final Map<String, Integer> ipAttempts = new HashMap<>();
    private final LongSupplier nanoTime;

    private long windowStartedAt;
    private int totalAttempts;

    public DelegateAuthRateLimiter() {
        this(System::nanoTime);
    }

    DelegateAuthRateLimiter(LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
        this.windowStartedAt = nanoTime.getAsLong();
    }

    public synchronized void checkIp(String ip) {
        resetWindowIfExpired();

        if (totalAttempts >= MAX_TOTAL_ATTEMPTS) {
            throw tooManyRequests();
        }

        checkLimit(ipAttempts, ip, MAX_IP_ATTEMPTS);
        totalAttempts++;
    }

    public synchronized void checkPhone(String phone) {
        resetWindowIfExpired();
        checkLimit(phoneAttempts, phone, MAX_PHONE_ATTEMPTS);
    }

    private void checkLimit(
            Map<String, Integer> attempts,
            String key,
            int limit) {

        int count = attempts.getOrDefault(key, 0);

        if (count >= limit) {
            throw tooManyRequests();
        }

        attempts.put(key, count + 1);
    }

    private void resetWindowIfExpired() {
        long now = nanoTime.getAsLong();

        if (now - windowStartedAt >= WINDOW_NANOS) {
            phoneAttempts.clear();
            ipAttempts.clear();
            totalAttempts = 0;
            windowStartedAt = now;
        }
    }

    private AuthException tooManyRequests() {
        return new AuthException(
                429,
                "TOO_MANY_REQUESTS",
                "잠시 후 다시 시도해 주세요.");
    }
}
