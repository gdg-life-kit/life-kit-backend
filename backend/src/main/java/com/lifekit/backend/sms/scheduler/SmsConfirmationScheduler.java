package com.lifekit.backend.sms.scheduler;

import com.lifekit.backend.sms.sender.SmsReceiptLookup;
import com.lifekit.backend.sms.service.SmsMessageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

// 발송 중지 중에도 기존 건의 접수 확인만 운영할 수 있도록 발송 설정과 분리한다.
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "lifekit.sms.confirmation-enabled", havingValue = "true")
public class SmsConfirmationScheduler {

    private static final Logger log = LoggerFactory.getLogger(SmsConfirmationScheduler.class);
    private final SmsMessageService service;
    private final SmsReceiptLookup lookup;
    private final int batchSize;
    private long afterId;

    public SmsConfirmationScheduler(SmsMessageService service, SmsReceiptLookup lookup,
                                    @Value("${lifekit.sms.confirmation-batch-size:50}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("접수 확인 건수는 양수여야 합니다.");
        }
        this.service = service;
        this.lookup = lookup;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${lifekit.sms.confirmation-delay:1m}")
    public void confirmPending() {
        // 앞쪽 미확정 건이 계속 남아도 뒤쪽 업무까지 확인한다. 마지막 페이지 뒤에는 처음부터 다시 조회한다.
        var attempts = service.confirmationCandidates(afterId, batchSize);
        if (attempts.isEmpty() && afterId != 0) {
            afterId = 0;
            attempts = service.confirmationCandidates(0, batchSize);
        }
        for (var attempt : attempts) {
            try {
                service.confirm(attempt, lookup);
            } catch (RuntimeException failure) {
                log.warn("문자 접수 확인 보류 (messageId={}, attempt={})", attempt.messageId(), attempt.number());
            }
        }
        afterId = attempts.size() == batchSize ? attempts.getLast().messageId() : 0;
    }
}
