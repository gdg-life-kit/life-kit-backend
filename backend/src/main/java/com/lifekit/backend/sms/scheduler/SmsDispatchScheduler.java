package com.lifekit.backend.sms.scheduler;

import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsMessageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

// 실제 제공자가 없는 환경에서 자동 발송하지 않는다. 활성화 시 발송기 빈이 반드시 필요하다.
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "lifekit.sms.enabled", havingValue = "true")
public class SmsDispatchScheduler {

    private static final Logger log = LoggerFactory.getLogger(SmsDispatchScheduler.class);
    private final SmsMessageService service;
    private final SmsSender sender;
    private final int batchSize;

    public SmsDispatchScheduler(SmsMessageService service, SmsSender sender,
                                @Value("${lifekit.sms.batch-size:50}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("문자 처리 건수는 양수여야 합니다.");
        }
        this.service = service;
        this.sender = sender;
        this.batchSize = batchSize;
    }

    // 첫 발송과 재시도는 같은 대기열을 사용한다. 한 건의 오류가 나머지 업무를 막지 않도록 분리한다.
    @Scheduled(fixedDelayString = "${lifekit.sms.dispatch-delay:30s}")
    public void dispatchDue() {
        for (long id : service.dueIds(batchSize)) {
            try {
                service.dispatch(id, sender);
            } catch (RuntimeException failure) {
                // 예외 원문에는 수신 번호나 문자 링크가 포함될 수 있다.
                log.warn("문자 발송 처리 보류 (messageId={}, type={})", id, failure.getClass().getSimpleName());
            }
        }
    }
}
