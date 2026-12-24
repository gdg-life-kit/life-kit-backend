package com.lifekit.backend.sms.service;

import com.lifekit.backend.sms.entity.SmsDeliveryStatus;
import com.lifekit.backend.sms.entity.SmsMessage;
import com.lifekit.backend.sms.entity.SmsMessage.StopReason;
import com.lifekit.backend.sms.repository.SmsMessageRepository;
import com.lifekit.backend.sms.sender.SmsReceiptLookup;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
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
    private final Clock clock;
    private final SmsDispatchGuard guard;
    private final SmsTaskLinks links;
    private final ApplicationEventPublisher events;
    private final Duration confirmationTimeout;
    private final Duration confirmationInterval;

    public SmsMessageService(SmsMessageRepository repository, PlatformTransactionManager manager,
                             SmsDispatchGuard guard, SmsTaskLinks links,
                             ApplicationEventPublisher events, ObjectProvider<Clock> clocks,
                             @Value("${lifekit.sms.confirmation-timeout:10m}") Duration confirmationTimeout,
                             @Value("${lifekit.sms.confirmation-interval:5m}") Duration confirmationInterval,
                             @Value("${lifekit.sms.retry-minutes:1,5,15}") List<Long> retryMinutes) {
        this.guard = guard;
        this.links = links;
        this.events = events;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        if (!confirmationTimeout.isPositive()) {
            throw new IllegalArgumentException("접수 확인 대기 시간은 양수여야 합니다.");
        }
        if (confirmationInterval.compareTo(Duration.ofSeconds(1)) < 0) {
            throw new IllegalArgumentException("접수 재조회 간격은 1초 이상이어야 합니다.");
        }
        this.confirmationInterval = confirmationInterval;
        this.confirmationTimeout = confirmationTimeout;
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
        var reservation = transaction.execute(status -> repository.lockById(id).map(message -> {
            var previous = message.getLastAttemptAt();
            return message.claim(now()) ? new Reservation(message, previous) : null;
        }).orElse(null));
        if (reservation == null) {
            return false;
        }

        var claimed = reservation.message();
        var attempt = new SmsSender.Attempt(id, claimed.getRetryCount() + 1);
        // 선점 커밋 후 매번 최신 상태를 확인한다. 재시도도 같은 검사를 거쳐야 한다.
        IssuedToken token;
        try {
            token = transaction.execute(status -> {
                repository.lockHandoverStatus(id).orElseThrow();
                var decision = guard.check(attempt);
                var message = repository.lockById(id).orElseThrow();
                if (decision instanceof SmsDispatchGuard.Stopped stopped) {
                    message.releaseBeforeSend(reservation.previousAttemptAt(), stopped.reason(), null);
                    return null;
                }
                // 발급과 시도 연결이 함께 커밋된 뒤에만 외부 발송기를 호출한다.
                return links.issue(message, attempt.number(), ((SmsDispatchGuard.Allowed) decision).shareUntil());
            });
        } catch (RuntimeException unavailable) {
            // 권한 조회·발급 장애는 발송 횟수를 쓰지 않고 1분 뒤 재확인한다.
            release(reservation, attempt, now().plusMinutes(1));
            throw new IllegalStateException("문자 발송 준비를 완료할 수 없습니다.");
        }
        if (token == null) {
            return false;
        }

        SmsSender.Result result = send(claimed, attempt, sender, token);
        transaction.executeWithoutResult(status -> {
            var stop = lockStopReason(id);
            SmsMessage message = repository.lockById(id).orElseThrow();
            if (message.awaitingResult(attempt.number())) {
                applyResult(message, result, stop);
            }
        });
        return true;
    }

    private record Reservation(SmsMessage message, LocalDateTime previousAttemptAt) {}

    private void release(Reservation reservation, SmsSender.Attempt attempt,
                         LocalDateTime resumeAt) {
        transaction.executeWithoutResult(status -> {
            var stop = lockStopReason(attempt.messageId());
            repository.lockById(attempt.messageId())
                    .filter(message -> message.awaitingResult(attempt.number()))
                    .ifPresent(message -> message.releaseBeforeSend(reservation.previousAttemptAt(),
                            stop, stop == null ? resumeAt : null));
        });
    }

    // 종료·만료 처리와 동일하게 인계 → 업무 → 문자 순으로 잠근다.
    private StopReason lockStopReason(long messageId) {
        if ("ENDED".equals(repository.lockHandoverStatus(messageId).orElseThrow())) {
            return StopReason.HANDOVER_ENDED;
        }
        var deadline = repository.lockShareUntil(messageId).orElseThrow();
        return now().isBefore(deadline) ? null : StopReason.SHARE_EXPIRED;
    }

    // 시간 경과만으로는 발송 실패를 확정할 수 없다. 선점 후 중단 건도 접수 조회만 허용한다.
    @Transactional(readOnly = true)
    public List<SmsSender.Attempt> confirmationCandidates(long afterId, int batchSize) {
        if (afterId < 0 || batchSize < 1) {
            throw new IllegalArgumentException("조회 시작 ID와 건수를 확인하세요.");
        }
        var now = now();
        return repository.findUnconfirmed(now.minus(confirmationTimeout), now, afterId, Limit.of(batchSize))
                .stream().map(row -> new SmsSender.Attempt(row.getId(), row.getRetryCount() + 1)).toList();
    }

    // 조회를 선점하고 커밋한 뒤 외부 제공자를 호출한다. 중단·통신 장애 시에도 발송 대기열에 넣지 않는다.
    @Transactional(propagation = Propagation.NEVER)
    public boolean confirm(SmsSender.Attempt attempt, SmsReceiptLookup lookup) {
        Objects.requireNonNull(lookup);
        var reservedUntil = transaction.execute(status -> repository.lockById(attempt.messageId())
                .filter(message -> message.claimConfirmation(attempt.number(), now(), confirmationTimeout, confirmationInterval))
                .map(SmsMessage::getNextConfirmationAt).orElse(null));
        if (reservedUntil == null) {
            return false;
        }

        SmsSender.Result result;
        try {
            result = lookup.lookup(attempt);
        } catch (RuntimeException unavailable) {
            // 제공자 예외에는 요청 본문과 수신 정보가 포함될 수 있다.
            throw new IllegalStateException("문자 접수 여부를 확인할 수 없습니다.");
        }
        if (result == null || isUnknown(result)) {
            return false;
        }
        return Boolean.TRUE.equals(transaction.execute(status -> {
            var stop = lockStopReason(attempt.messageId());
            var message = repository.lockById(attempt.messageId()).orElseThrow();
            // 조회 중 새 작업자가 선점했거나 원래 발송 결과가 도착했다면 이전 조회 결과를 버린다.
            return reservedUntil.equals(message.getNextConfirmationAt()) && reconcile(message, attempt, result, stop);
        }));
    }

    private boolean isUnknown(SmsSender.Result result) {
        return result instanceof SmsSender.Rejected rejected && rejected.reason() == SmsMessage.Failure.UNKNOWN;
    }

    // 제공자 조회로 접수 여부가 확정된 경우에만 호출한다. 조회 자체는 DB 잠금 밖에서 수행한다.
    @Transactional
    public boolean reconcile(SmsSender.Attempt attempt, SmsSender.Result result) {
        Objects.requireNonNull(result);
        if (isUnknown(result)) {
            return false;
        }
        var stop = lockStopReason(attempt.messageId());
        return reconcile(repository.lockById(attempt.messageId()).orElseThrow(), attempt, result, stop);
    }

    private boolean reconcile(SmsMessage message, SmsSender.Attempt attempt, SmsSender.Result result, StopReason stop) {
        boolean interrupted = message.awaitingResult(attempt.number())
                && !message.getLastAttemptAt().isAfter(now().minus(confirmationTimeout));
        if (!interrupted && !message.reopenUnknown(attempt.number())) {
            return false;
        }
        applyResult(message, result, stop);
        return true;
    }

    private void applyResult(SmsMessage message, SmsSender.Result result, StopReason stop) {
        switch (result) {
            case SmsSender.Accepted accepted -> message.sent(accepted.providerMessageId(), now());
            case SmsSender.Rejected rejected -> {
                var time = now();
                // 응답 유실은 접수됐을 수 있으므로 미접수가 확정될 때까지 링크를 보존한다.
                if (rejected.reason() != SmsMessage.Failure.UNKNOWN) {
                    links.revoke(message, time);
                }
                message.failed(rejected.reason(), time, delays);
                if (stop != null && message.getNextRetryAt() != null) {
                    // 종료·만료 후 늦게 도착한 미접수 결과로 재시도 대기열이 되살아나지 않게 한다.
                    message.stopPending(stop);
                } else if (message.getStatus() == SmsDeliveryStatus.FAILED) {
                    // 최종 실패 전이와 같은 트랜잭션에서 #27 알림 처리를 연결한다.
                    events.publishEvent(new SmsDeliveryFailed(message.getId(), message.getHandoverTaskId()));
                }
            }
        }
    }

    private SmsSender.Result send(SmsMessage message, SmsSender.Attempt attempt,
                                  SmsSender sender, IssuedToken token) {
        try {
            return Objects.requireNonNull(sender.sendTaskRequest(attempt,
                    message.getHandoverTaskId(), message.getRecipientPhoneNumber(), token));
        } catch (RuntimeException e) {
            // 제공자가 접수한 뒤 응답만 유실됐을 수도 있다. 예외 원문에는 개인정보가 포함될 수 있다.
            return new SmsSender.Rejected(SmsMessage.Failure.UNKNOWN);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }
}
