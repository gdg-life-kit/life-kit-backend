package com.lifekit.backend.auth.kakao.service;

import com.lifekit.backend.auth.service.AuthException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class KakaoRateLimiter {

    private static final int MAX_REQUESTS = 20;
    private static final int MAX_TOTAL_REQUESTS = 1000;

    private final Map<String, Integer> attempts = new HashMap<>();

    private long currentWindow = -1;
    private int totalRequests;

    public synchronized void check(String operation, String ipAddress) {
        long window = Instant.now().getEpochSecond() / 60;

        if (currentWindow != window) {
            attempts.clear();
            totalRequests = 0;
            currentWindow = window;
        }

        String key = operation + ":" + ipAddress;
        int count = attempts.getOrDefault(key, 0);

        if (count >= MAX_REQUESTS
                || totalRequests >= MAX_TOTAL_REQUESTS) {

            throw new AuthException(
                    429,
                    "TOO_MANY_REQUESTS",
                    "잠시 후 다시 시도해 주세요.");
        }

        attempts.put(key, count + 1);
        totalRequests++;
    }
}
