package com.lifekit.backend.ratelimit;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;

// API마다 잠금을 분리하고, 만료 처리·용량 확인·신규 등록은 원자적으로 수행한다.
final class SlidingWindow {

    private final Clock clock;
    private final int limit;
    private final int capacity;
    private final Duration window;
    private final LinkedHashMap<String, ArrayDeque<Instant>> attempts = new LinkedHashMap<>();
    private Instant lastTime = Instant.MIN;

    SlidingWindow(Clock clock, RateLimitPolicy policy, RateLimitType type) {
        this.clock = clock;
        limit = policy.limit(type);
        capacity = policy.maxKeysPerType();
        window = policy.window(type);
    }

    synchronized void check(String key) {
        // 시계가 뒤로 조정돼도 큐의 시각 순서를 유지한다.
        Instant time = clock.instant();
        Instant now = time.isBefore(lastTime) ? lastTime : time;
        lastTime = now;
        Instant cutoff = now.minus(window);

        // 마지막 허용 시각 순으로 정렬돼 있으므로 만료된 주체만 앞에서 제거한다.
        while (!attempts.isEmpty() && !attempts.firstEntry().getValue().getLast().isAfter(cutoff)) {
            attempts.pollFirstEntry();
        }

        var times = attempts.get(key);
        if (times == null) {
            // 새 식별자로 기존 제한을 밀어내지 못하도록 활성 기록은 유지한다.
            if (attempts.size() >= capacity) {
                // 새 주체의 자리는 가장 오래 비활성인 주체의 마지막 요청이 만료될 때 생긴다.
                throw blockedUntilExpiry(attempts.firstEntry().getValue().getLast(), now);
            }
            times = new ArrayDeque<>();
        }

        // (현재 - 구간, 현재]만 집계한다. 거부된 요청은 횟수와 만료 시점을 바꾸지 않는다.
        while (!times.isEmpty() && !times.getFirst().isAfter(cutoff)) {
            times.removeFirst();
        }
        if (times.size() >= limit) {
            throw blockedUntilExpiry(times.getFirst(), now);
        }
        times.addLast(now);
        attempts.putLast(key, times);
    }

    private RateLimitExceededException blockedUntilExpiry(Instant accepted, Instant now) {
        // HTTP 대기 시간은 정수 초다. 만료 직전에 0초를 안내해 즉시 재시도하지 않도록 올림한다.
        Duration remaining = window.minus(Duration.between(accepted, now));
        long seconds = remaining.getSeconds() + (remaining.getNano() == 0 ? 0 : 1);
        return new RateLimitExceededException(seconds);
    }
}
