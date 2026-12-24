package com.lifekit.backend.sms.entity;

import jakarta.persistence.*;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "sms_messages")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SmsMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    private long version;

    @Column(nullable = false, updatable = false)
    private long handoverTaskId;

    // 접수 결과가 늦게 도착해도 해당 시도에서 발급한 토큰만 회수한다.
    private Long accessTokenId;

    public void bindToken(int attemptNumber, long tokenId) {
        if (!awaitingResult(attemptNumber) || accessTokenId != null || tokenId <= 0) {
            throw new IllegalStateException("현재 발송 시도에 토큰을 연결할 수 없습니다.");
        }
        accessTokenId = tokenId;
    }

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private SmsMessageType messageType = SmsMessageType.TASK_REQUEST;

    @Column(nullable = false, updatable = false, length = 20)
    private String recipientPhoneNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SmsDeliveryStatus status = SmsDeliveryStatus.QUEUED;

    @Column(length = 100)
    private String providerMessageId;

    public enum Failure { TEMPORARY, PERMANENT, UNKNOWN }

    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    private Failure failureCode;

    // HAND-04는 세 가지 발송 상태만 제공한다. 정책상 발송 중단은 제공자 실패와 구분한다.
    public enum StopReason { HANDOVER_ENDED, SHARE_EXPIRED, ACCESS_REVOKED, DELEGATION_ENDED,
        ALREADY_DECIDED, RECIPIENT_MISMATCH }

    @Enumerated(EnumType.STRING)
    @Column(length = 30)
    private StopReason stopReason;

    private int retryCount;
    private LocalDateTime nextRetryAt;
    private LocalDateTime lastAttemptAt;
    // 접수 조회 대기는 발송 대기와 독립적이다. 조회 자체는 retryCount를 사용하지 않는다.
    private LocalDateTime nextConfirmationAt;
    private LocalDateTime sentAt;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    public SmsMessage(long taskId, String phone, LocalDateTime now) {
        if (taskId <= 0 || phone == null || phone.isBlank() || phone.length() > 20) {
            throw new IllegalArgumentException("업무 ID 또는 수신 번호가 올바르지 않습니다.");
        }
        handoverTaskId = taskId;
        recipientPhoneNumber = phone;
        createdAt = Objects.requireNonNull(now);
        nextRetryAt = now;
    }

    // 최초 발송·재시도 대기만 중단한다. 실제 시도 횟수와 마지막 시각은 이력으로 남긴다.
    public void stopForEndedHandover() {
        stopPending(StopReason.HANDOVER_ENDED);
    }

    public void stopPending(StopReason reason) {
        if (status == SmsDeliveryStatus.QUEUED && nextRetryAt != null) {
            status = SmsDeliveryStatus.FAILED;
            stopReason = Objects.requireNonNull(reason);
            failureCode = null;
            nextRetryAt = null;
        }
    }

    // 최초 시도는 재시도 횟수에서 제외한다. 발송 중에는 다른 작업자가 선택할 수 없다.
    public boolean claim(LocalDateTime now) {
        if (status != SmsDeliveryStatus.QUEUED || nextRetryAt == null || now.isBefore(nextRetryAt)) {
            return false;
        }
        if (lastAttemptAt != null) {
            retryCount++;
        }
        nextRetryAt = null;
        lastAttemptAt = now;
        failureCode = null;
        return true;
    }

    // 제공자를 호출하기 전에 중단한 선점은 발송 횟수에 포함하지 않는다.
    public void releaseBeforeSend(LocalDateTime previousAttemptAt, StopReason reason, LocalDateTime resumeAt) {
        requireClaim();
        if ((reason == null) == (resumeAt == null)) {
            throw new IllegalArgumentException("중단 사유 또는 재확인 시각 중 하나가 필요합니다.");
        }
        if (previousAttemptAt != null) {
            retryCount--;
        }
        nextConfirmationAt = null;
        lastAttemptAt = previousAttemptAt;
        nextRetryAt = resumeAt;
        stopReason = reason;
        if (reason != null) {
            status = SmsDeliveryStatus.FAILED;
        }
    }

    public boolean awaitingResult(int attemptNumber) {
        return status == SmsDeliveryStatus.QUEUED && lastAttemptAt != null && nextRetryAt == null
                && retryCount + 1 == attemptNumber && failureCode == null;
    }

    public void sent(String providerId, LocalDateTime now) {
        requireClaim();
        nextConfirmationAt = null;
        sentAt = Objects.requireNonNull(now);
        providerMessageId = providerId;
        status = SmsDeliveryStatus.SENT;
    }

    public void failed(Failure reason, LocalDateTime now, List<Duration> delays) {
        requireClaim();
        nextConfirmationAt = null;
        failureCode = Objects.requireNonNull(reason);
        // 타임아웃 등으로 접수 여부를 모르면 결과 확인 전까지 자동 발송을 보류한다.
        if (reason == Failure.UNKNOWN) {
            return;
        }
        accessTokenId = null;
        if (reason == Failure.TEMPORARY && retryCount < delays.size()) {
            nextRetryAt = now.plus(delays.get(retryCount));
        } else {
            status = SmsDeliveryStatus.FAILED;
        }
    }

    // 잠금 안에서 시도 번호와 대기 시간을 재검사한다. 조회 프로세스가 중단돼도 다음 시각에 복구한다.
    public boolean claimConfirmation(int number, LocalDateTime now, Duration timeout, Duration interval) {
        if (status != SmsDeliveryStatus.QUEUED || nextRetryAt != null || lastAttemptAt == null
                || number != retryCount + 1 || (nextConfirmationAt != null && now.isBefore(nextConfirmationAt))) {
            return false;
        }
        boolean interrupted = awaitingResult(number) && !lastAttemptAt.isAfter(now.minus(timeout));
        if (failureCode != Failure.UNKNOWN && !interrupted) {
            return false;
        }
        // 조회 결과 반영 시 DB에서 다시 읽은 DATETIME(6)과 선점 시각을 정확히 비교한다.
        nextConfirmationAt = now.plus(interval).truncatedTo(ChronoUnit.MICROS);
        return true;
    }

    // UNKNOWN 상태의 동일 시도만 복구한다. 늦게 도착한 이전 시도의 결과는 무시한다.
    public boolean reopenUnknown(int attemptNumber) {
        if (failureCode != Failure.UNKNOWN || attemptNumber != retryCount + 1) {
            return false;
        }
        failureCode = null;
        return true;
    }

    private void requireClaim() {
        if (status != SmsDeliveryStatus.QUEUED || lastAttemptAt == null
                || nextRetryAt != null || failureCode != null) {
            throw new IllegalStateException("발송 처리 중인 문자가 아닙니다.");
        }
    }
}
