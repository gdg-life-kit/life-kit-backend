package com.lifekit.backend.expiry.scheduler;

import com.lifekit.backend.expiry.service.ShareExpiryService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

// 실제 처리 구현을 연결한 환경에서만 활성화한다. 활성화 후 구현이 없으면 시작 시점에 확인된다.
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "lifekit.expiry.enabled", havingValue = "true")
public class ShareExpiryScheduler {

    private final ShareExpiryService service;
    private final ShareExpiryProcessor processor;

    public ShareExpiryScheduler(ShareExpiryService service, ShareExpiryProcessor processor) {
        this.service = service;
        this.processor = processor;
    }

    @Scheduled(cron = "${lifekit.expiry.expire-cron:0 * * * * *}", zone = ShareExpiryService.KOREA)
    public void expireTasks() {
        processor.expireTasks(service.currentPolicy());
    }

    // 오전 9시 이후 등록·재시작된 업무도 당일 다시 확인한다. 중복 차단은 처리 트랜잭션에서 수행한다.
    @Scheduled(cron = "${lifekit.expiry.reminder-cron:0 * 9-23 * * *}", zone = ShareExpiryService.KOREA)
    public void notifyOwners() {
        processor.notifyOwners(service.currentPolicy());
    }
}
