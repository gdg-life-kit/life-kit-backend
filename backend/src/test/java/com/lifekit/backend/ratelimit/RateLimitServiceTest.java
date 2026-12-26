package com.lifekit.backend.ratelimit;

import static com.lifekit.backend.ratelimit.RateLimitType.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class RateLimitServiceTest {

    private final Instant start = Instant.parse("2026-12-20T00:00:00Z");
    private final Clock clock = mock(Clock.class);
    private final RateLimitService service = new RateLimitService(
            new RateLimitPolicy(100, Map.of(), Map.of()), clock);

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(start);
    }

    @ParameterizedTest
    @CsvSource({"LINK_01,30", "LINK_02,10", "LINK_04,20"})
    void linkQuotaIsIndependentForEachTokenAndApi(RateLimitType type, int limit) {
        for (int i = 0; i < limit; i++) {
            service.checkTaskLink(type, 1);
        }
        assertThrows(RateLimitExceededException.class, () -> service.checkTaskLink(type, 1));
        service.checkTaskLink(type, 2);
        service.checkTaskLink(type == LINK_01 ? LINK_02 : LINK_01, 1);
        service.checkHandoverStart(1);
    }

    @Test
    void eachAcceptedRequestExpiresSeparatelyAndDenialsDoNotExtendWindow() {
        service.checkHandoverStart(1);
        when(clock.instant()).thenReturn(start.plusSeconds(20));
        for (int i = 0; i < 4; i++) {
            service.checkHandoverStart(1);
        }
        assertThrows(RateLimitExceededException.class, () -> service.checkHandoverStart(1));
        service.checkHandoverStart(2);
        when(clock.instant()).thenReturn(start.plusSeconds(60).minusNanos(1));
        assertThrows(RateLimitExceededException.class, () -> service.checkHandoverStart(1));
        when(clock.instant()).thenReturn(start.plusSeconds(60));
        service.checkHandoverStart(1);
        when(clock.instant()).thenReturn(start.plusSeconds(60).plusNanos(1));
        assertThrows(RateLimitExceededException.class, () -> service.checkHandoverStart(1));
        when(clock.instant()).thenReturn(start.plusSeconds(80));
        service.checkHandoverStart(1);
    }

    @Test
    void retryAfterRoundsUpWithoutExtendingDeniedRequests() {
        var limited = new RateLimitService(
                new RateLimitPolicy(10, Map.of(LINK_04, 1), Map.of(LINK_04, Duration.ofMillis(1500))), clock);
        limited.checkTaskLink(LINK_04, 7);
        assertEquals(2, assertThrows(RateLimitExceededException.class,
                () -> limited.checkTaskLink(LINK_04, 7)).retryAfterSeconds());
        when(clock.instant()).thenReturn(start.plusMillis(1499));
        assertEquals(1, assertThrows(RateLimitExceededException.class,
                () -> limited.checkTaskLink(LINK_04, 7)).retryAfterSeconds());
        when(clock.instant()).thenReturn(start.plusMillis(1500));
        limited.checkTaskLink(LINK_04, 7);
    }

    @Test
    void capacityWaitsForTheLastRequestOfTheOldestActiveKey() {
        var limited = new RateLimitService(new RateLimitPolicy(1, Map.of(), Map.of()), clock);
        limited.checkHandoverStart(1);
        when(clock.instant()).thenReturn(start.plusSeconds(10));
        limited.checkHandoverStart(1);
        when(clock.instant()).thenReturn(start.plusSeconds(20));
        assertEquals(50, assertThrows(RateLimitExceededException.class,
                () -> limited.checkHandoverStart(2)).retryAfterSeconds());
        when(clock.instant()).thenReturn(start.plusSeconds(70));
        limited.checkHandoverStart(2);
    }

    @Test
    void invalidLinksShareOneQuotaPerAddress() throws Exception {
        var first = InetAddress.getByName("192.0.2.1");
        for (int i = 0; i < 30; i++) {
            service.checkInvalidLink(first);
        }
        var error = assertThrows(RateLimitExceededException.class,
                () -> service.checkInvalidLink(InetAddress.getByAddress(first.getAddress())));
        assertFalse(error.toString().contains(first.getHostAddress()));
        service.checkInvalidLink(InetAddress.getByName("192.0.2.2"));
        service.checkTaskLink(LINK_01, 1);
    }

    @Test
    void capacityProtectsLiveKeysAndReleasesOnlyExpiredOnes() {
        var limited = new RateLimitService(new RateLimitPolicy(2, Map.of(HAND_02, 2), Map.of()), clock);
        limited.checkHandoverStart(1);
        limited.checkHandoverStart(2);
        when(clock.instant()).thenReturn(start.plusSeconds(10));
        limited.checkHandoverStart(1);
        assertThrows(RateLimitExceededException.class, () -> limited.checkHandoverStart(3));
        limited.checkTaskLink(LINK_02, 3);
        when(clock.instant()).thenReturn(start.plusSeconds(60));
        limited.checkHandoverStart(3);
        assertThrows(RateLimitExceededException.class, () -> limited.checkHandoverStart(2));
        limited.checkHandoverStart(1);
        assertThrows(RateLimitExceededException.class, () -> limited.checkHandoverStart(1));
    }

    @Test
    void rejectsWrongSubjectTypesAndInvalidPolicies() {
        assertThrows(IllegalArgumentException.class, () -> service.checkHandoverStart(0));
        assertThrows(IllegalArgumentException.class, () -> service.checkTaskLink(LINK_02, -1));
        assertThrows(IllegalArgumentException.class, () -> service.checkTaskLink(HAND_02, 1));
        assertThrows(IllegalArgumentException.class, () -> service.checkTaskLink(INVALID_LINK, 1));
        assertThrows(IllegalArgumentException.class, () -> new RateLimitPolicy(0, null, null));
        assertThrows(IllegalArgumentException.class, () -> new RateLimitPolicy(1, Map.of(HAND_02, 0), null));
        assertThrows(IllegalArgumentException.class,
                () -> new RateLimitPolicy(1, null, Map.of(LINK_04, Duration.ZERO)));
    }

    @Test
    void springConfigurationOverridesOnlyRequestedPolicies() {
        new ApplicationContextRunner().withUserConfiguration(RateLimitService.class)
                .withPropertyValues("lifekit.rate-limit.max-keys-per-type=100",
                        "lifekit.rate-limit.limits.hand-02=1",
                        "lifekit.rate-limit.windows.hand-02=3s")
                .run(context -> {
                    var policy = context.getBean(RateLimitPolicy.class);
                    assertEquals(100, policy.maxKeysPerType());
                    assertEquals(30, policy.limit(LINK_01));
                    var limited = new RateLimitService(policy, clock);
                    limited.checkHandoverStart(1);
                    assertThrows(RateLimitExceededException.class, () -> limited.checkHandoverStart(1));
                    when(clock.instant()).thenReturn(start.plusSeconds(3));
                    limited.checkHandoverStart(1);
                });
    }

    @Test
    void concurrentStartsAllowExactlyFiveRequests() throws Exception {
        int workers = 16;
        var barrier = new CyclicBarrier(workers);
        try (var executor = Executors.newFixedThreadPool(workers)) {
            var results = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < workers; i++) {
                results.add(executor.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    try {
                        service.checkHandoverStart(1);
                        return true;
                    } catch (RateLimitExceededException denied) {
                        return false;
                    }
                }));
            }
            int accepted = 0;
            for (var result : results) {
                if (result.get(15, TimeUnit.SECONDS)) {
                    accepted++;
                }
            }
            assertEquals(5, accepted);
        }
    }
}
