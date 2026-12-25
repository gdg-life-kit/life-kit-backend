package com.lifekit.backend.auth.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class DelegateAuthRateLimiterTest {

    private final AtomicLong clock = new AtomicLong();
    private final DelegateAuthRateLimiter rateLimiter =
            new DelegateAuthRateLimiter(clock::get);

    @Test
    void differentDelegatesCanAuthenticateFromSameIp() {
        String ip = "127.0.0.1";

        for (int i = 0; i < 5; i++) {
            rateLimiter.checkIp(ip);
            rateLimiter.checkPhone("01000000001");
        }

        assertThatThrownBy(
                () -> rateLimiter.checkPhone("01000000001"))
                .isInstanceOf(AuthException.class);

        assertThatCode(() -> {
            rateLimiter.checkIp(ip);
            rateLimiter.checkPhone("01000000002");
        }).doesNotThrowAnyException();
    }

    @Test
    void ipRequestsAreLimited() {
        String ip = "127.0.0.1";

        for (int i = 0; i < 60; i++) {
            rateLimiter.checkIp(ip);
        }

        assertThatThrownBy(() -> rateLimiter.checkIp(ip))
                .isInstanceOf(AuthException.class);

        assertThatCode(() -> rateLimiter.checkIp("127.0.0.2"))
                .doesNotThrowAnyException();
    }

    @Test
    void requestLimitsResetAfterOneMinute() {
        String phone = "01000000001";
        String ip = "127.0.0.1";

        for (int i = 0; i < 5; i++) {
            rateLimiter.checkPhone(phone);
        }

        for (int i = 0; i < 60; i++) {
            rateLimiter.checkIp(ip);
        }

        clock.addAndGet(TimeUnit.MINUTES.toNanos(1));

        assertThatCode(() -> {
            rateLimiter.checkIp(ip);
            rateLimiter.checkPhone(phone);
        }).doesNotThrowAnyException();
    }
}
