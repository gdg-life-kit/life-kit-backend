package com.lifekit.backend.tasklink.service;

import com.lifekit.backend.tasklink.repository.TaskAccessTokenRepository;
import java.time.Clock;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration
public class SmsTokenTestConfiguration {

    // 발송과 링크 검증에서 같은 테스트 시각을 사용한다.
    @Bean
    @Primary
    TaskAccessTokenService smsTokens(TaskAccessTokenRepository repository, Clock clock) {
        return new TaskAccessTokenService(repository, clock);
    }
}
