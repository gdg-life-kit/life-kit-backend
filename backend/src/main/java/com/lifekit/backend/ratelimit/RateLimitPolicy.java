package com.lifekit.backend.ratelimit;

import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("lifekit.rate-limit")
public record RateLimitPolicy(
        @DefaultValue("10000") int maxKeysPerType,
        Map<RateLimitType, Integer> limits,
        Map<RateLimitType, Duration> windows) {

    public RateLimitPolicy {
        limits = limits == null ? Map.of() : Map.copyOf(limits);
        windows = windows == null ? Map.of() : Map.copyOf(windows);
        if (maxKeysPerType <= 0 || limits.values().stream().anyMatch(value -> value <= 0)
                || windows.values().stream().anyMatch(duration -> !duration.isPositive())) {
            throw new IllegalArgumentException("요청 제한 횟수, 구간 및 저장 용량은 양수여야 합니다.");
        }
    }

    int limit(RateLimitType type) {
        return limits.getOrDefault(type, type.defaultLimit);
    }

    Duration window(RateLimitType type) {
        return windows.getOrDefault(type, Duration.ofMinutes(1));
    }
}
