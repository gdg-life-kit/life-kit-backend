package com.lifekit.backend.sms.entity;

import jakarta.persistence.*;
import java.time.Duration;
import java.time.LocalDateTime;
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

    private int retryCount;
    private LocalDateTime nextRetryAt;
    private LocalDateTime lastAttemptAt;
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

    public void sent(String providerId, LocalDateTime now) {
        requireClaim();
        sentAt = Objects.requireNonNull(now);
        providerMessageId = providerId;
        status = SmsDeliveryStatus.SENT;
    }

    public void failed(Failure reason, LocalDateTime now, List<Duration> delays) {
        requireClaim();
        failureCode = Objects.requireNonNull(reason);
        // 타임아웃 등으로 접수 여부를 모르면 결과 확인 전까지 자동 발송을 보류한다.
        if (reason == Failure.UNKNOWN) {
            return;
        }
        if (reason == Failure.TEMPORARY && retryCount < delays.size()) {
            nextRetryAt = now.plus(delays.get(retryCount));
        } else {
            status = SmsDeliveryStatus.FAILED;
        }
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
