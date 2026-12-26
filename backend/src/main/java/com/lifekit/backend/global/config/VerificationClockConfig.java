package com.lifekit.backend.global.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class VerificationClockConfig {

    @Bean
    Clock verificationClock() {
        return Clock.systemUTC();
    }
}
