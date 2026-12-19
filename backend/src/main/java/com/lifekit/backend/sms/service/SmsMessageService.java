package com.lifekit.backend.sms.service;

import com.lifekit.backend.sms.entity.SmsMessage;
import com.lifekit.backend.sms.repository.SmsMessageRepository;
import com.lifekit.backend.sms.sender.SmsSender;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class SmsMessageService {

    private final SmsMessageRepository repository;
    private final TransactionTemplate transaction;
    private final List<Duration> delays;

    public SmsMessageService(SmsMessageRepository repository, PlatformTransactionManager manager,
                             @Value("${lifekit.sms.retry-minutes:1,5,15}") List<Long> retryMinutes) {
        this.repository = repository;
        this.transaction = new TransactionTemplate(manager);
        if (retryMinutes.stream().anyMatch(minutes -> minutes <= 0)) {
            throw new IllegalArgumentException("재시도 간격은 양수여야 합니다.");
        }
        this.delays = retryMinutes.stream().map(Duration::ofMinutes).toList();
    }

    // HAND-02의 인계 생성과 함께 커밋한다. 업무별 중복 예약은 DB 제약으로도 차단한다.
    @Transactional
    public long enqueue(long handoverTaskId, String phone) {
        return repository.save(new SmsMessage(handoverTaskId, phone, now())).getId();
    }

    @Transactional(readOnly = true)
    public List<Long> dueIds(int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("조회 건수는 양수여야 합니다.");
        }
        return repository.findDueIds(now(), Limit.of(batchSize));
    }

    // 발송 전에 선점을 커밋한다. 네트워크 호출 동안 DB 잠금을 유지하지 않고,
    // 결과 저장 전에 중단되더라도 확인 없이 같은 문자를 다시 보내지 않는다.
    @Transactional(propagation = Propagation.NEVER)
    public boolean dispatch(long id, SmsSender sender) {
        Objects.requireNonNull(sender);
        SmsMessage claimed = transaction.execute(status -> repository.lockById(id)
                .filter(message -> message.claim(now())).orElse(null));
        if (claimed == null) {
            return false;
        }

        SmsSender.Result result = send(claimed, sender);
        transaction.executeWithoutResult(status -> {
            SmsMessage message = repository.lockById(id).orElseThrow();
            applyResult(message, result);
        });
        return true;
    }

    // 제공자 조회로 접수 여부가 확정된 경우에만 호출한다. 조회 자체는 DB 잠금 밖에서 수행한다.
    @Transactional
    public boolean reconcile(SmsSender.Attempt attempt, SmsSender.Result result) {
        Objects.requireNonNull(result);
        if (result instanceof SmsSender.Rejected rejected && rejected.reason() == SmsMessage.Failure.UNKNOWN) {
            return false;
        }
        var message = repository.lockById(attempt.messageId()).orElseThrow();
        if (!message.reopenUnknown(attempt.number())) {
            return false;
        }
        applyResult(message, result);
        return true;
    }

    private void applyResult(SmsMessage message, SmsSender.Result result) {
        switch (result) {
            case SmsSender.Accepted accepted -> message.sent(accepted.providerMessageId(), now());
            case SmsSender.Rejected rejected -> message.failed(rejected.reason(), now(), delays);
        }
    }

    private SmsSender.Result send(SmsMessage message, SmsSender sender) {
        try {
            return Objects.requireNonNull(sender.sendTaskRequest(new SmsSender.Attempt(message.getId(), message.getRetryCount() + 1),
                    message.getHandoverTaskId(), message.getRecipientPhoneNumber()));
        } catch (RuntimeException e) {
            // 제공자가 접수한 뒤 응답만 유실됐을 수도 있다. 예외 원문에는 개인정보가 포함될 수 있다.
            return new SmsSender.Rejected(SmsMessage.Failure.UNKNOWN);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }
}
