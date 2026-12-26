package com.lifekit.backend.idempotency.scheduler;

import com.lifekit.backend.idempotency.service.IdempotencyCleanupService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@RequiredArgsConstructor
@ConditionalOnProperty(name = "lifekit.idempotency.cleanup-enabled", havingValue = "true")
public class IdempotencyCleanupScheduler {

    private final IdempotencyCleanupService cleanup;

    // 한 번에 한 배치만 처리해 업무 요청과의 잠금 경합을 제한한다.
    @Scheduled(fixedDelayString = "${lifekit.idempotency.cleanup-delay:10m}")
    public void clean() {
        cleanup.deleteExpiredBatch();
    }
}
