package com.lifekit.backend.handover.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "handover_tasks")
public class HandoverTask {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 인계 종료와 담당자 응답이 겹쳐도 먼저 저장된 완료·회수 상태를 덮어쓰지 않는다.
    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "public_id", nullable = false, unique = true, length = 64)
    private String publicId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "handover_recipient_id", nullable = false)
    private HandoverRecipient recipient;

    @Column(name = "task_template_id", nullable = false)
    private Long taskTemplateId;

    @Column(name = "title", nullable = false, length = 100)
    private String title;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private HandoverTaskStatus status;

    @Column(name = "accepted_at")
    private LocalDateTime acceptedAt;

    @Column(name = "rejected_at")
    private LocalDateTime rejectedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Column(name = "rejection_reason", length = 255)
    private String rejectionReason;

    @Column(name = "share_until", nullable = false)
    private LocalDateTime shareUntil;

    @Column(name = "access_revoked_at")
    private LocalDateTime accessRevokedAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    HandoverTask(HandoverRecipient recipient, long templateId, String title, String description,
                 LocalDateTime shareUntil, LocalDateTime now) {
        if (!now.isBefore(shareUntil)) {
            throw new IllegalArgumentException("공유 기한이 지난 업무입니다.");
        }
        this.publicId = "rq_" + UUID.randomUUID();
        this.recipient = recipient;
        this.taskTemplateId = templateId;
        this.title = Objects.requireNonNull(title);
        this.description = description;
        this.status = HandoverTaskStatus.PENDING;
        this.shareUntil = shareUntil;
        this.createdAt = now;
        this.updatedAt = now;
    }

    // 만료 작업이 아직 실행되지 않았더라도 기한에 도달한 순간부터 링크를 차단한다.
    public boolean isAccessOpen(LocalDateTime now) {
        return accessRevokedAt == null && now.isBefore(shareUntil)
                && recipient.getHandover().getStatus() == HandoverStatus.ACTIVE;
    }

    public boolean canReadSharedInfo(LocalDateTime now) {
        return isAccessOpen(now) && switch (status) {
            case ACCEPTED, IN_PROGRESS, COMPLETED -> true;
            default -> false;
        };
    }

    public boolean accept(LocalDateTime now) {
        return decide(HandoverTaskStatus.ACCEPTED, null, now);
    }

    public boolean reject(String reason, LocalDateTime now) {
        return decide(HandoverTaskStatus.REJECTED, reason, now);
    }

    private boolean decide(HandoverTaskStatus decision, String reason, LocalDateTime now) {
        requireOpen(now);
        // 동일 결정 재전송 시 최초 응답 시각을 유지하고 거절 알림을 다시 만들지 않는다.
        if ((decision == HandoverTaskStatus.ACCEPTED && acceptedAt != null)
                || (decision == HandoverTaskStatus.REJECTED && rejectedAt != null)) {
            return false;
        }
        if (status != HandoverTaskStatus.PENDING) {
            throw new IllegalStateException("이미 응답한 업무입니다.");
        }
        if (decision == HandoverTaskStatus.ACCEPTED) {
            acceptedAt = now;
        } else {
            rejectedAt = now;
            rejectionReason = reason;
        }
        status = decision;
        updatedAt = now;
        return true;
    }

    public TaskProgressLog record(ProgressRecordType type, String note, LocalDateTime now) {
        requireOpen(now);
        if (status != HandoverTaskStatus.ACCEPTED && status != HandoverTaskStatus.IN_PROGRESS) {
            throw new IllegalStateException("수락 또는 진행 중인 업무만 기록할 수 있습니다.");
        }
        HandoverTaskStatus next = switch (type) {
            case NOTE -> HandoverTaskStatus.IN_PROGRESS;
            case COMPLETE -> HandoverTaskStatus.COMPLETED;
        };
        TaskProgressLog log = new TaskProgressLog(this, type, note, status, next, now);
        if (type == ProgressRecordType.COMPLETE) {
            completedAt = now;
        }
        status = next;
        updatedAt = now;
        return log;
    }

    private void requireOpen(LocalDateTime now) {
        if (!isAccessOpen(now)) {
            throw new IllegalStateException("공유가 종료된 업무입니다.");
        }
    }

    public void expire(LocalDateTime now) {
        if (!now.isBefore(shareUntil)) {
            revokeAccess(now);
        }
    }

    void revokeAccess(LocalDateTime now) {
        if (accessRevokedAt != null) {
            return;
        }
        // 담당자의 최종 응답은 보존하고, 종료와 기한 만료 중 먼저 발생한 사유를 기록한다.
        if (status != HandoverTaskStatus.COMPLETED && status != HandoverTaskStatus.REJECTED) {
            status = now.isBefore(shareUntil) ? HandoverTaskStatus.REVOKED : HandoverTaskStatus.EXPIRED;
        }
        accessRevokedAt = now;
        updatedAt = now;
    }
}
