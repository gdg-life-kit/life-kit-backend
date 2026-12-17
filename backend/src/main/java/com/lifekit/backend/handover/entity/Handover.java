package com.lifekit.backend.handover.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "handovers")
public class Handover {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "public_id", nullable = false, unique = true, length = 64)
    private String publicId;

    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Column(name = "initiated_by", nullable = false)
    private Long initiatedBy;

    @Column(name = "delegation_id")
    private Long delegationId;

    @Column(name = "handover_type", nullable = false, length = 20)
    private String handoverType;

    @Column(name = "situation", nullable = false, length = 30)
    private String situation;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private HandoverStatus status;

    @Column(name = "reason", length = 255)
    private String reason;

    @Column(name = "scheduled_at")
    private LocalDateTime scheduledAt;

    @Column(name = "started_at")
    private LocalDateTime startedAt;

    @Column(name = "expected_end_at")
    private LocalDateTime expectedEndAt;

    @Column(name = "ended_at")
    private LocalDateTime endedAt;

    @Column(name = "ended_by")
    private Long endedBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Getter(AccessLevel.NONE)
    @OneToMany(mappedBy = "handover")
    private List<HandoverRecipient> recipients = new ArrayList<>();

    // 외부 도메인은 ID로 참조한다. 호출자는 현재 대리인 연결과 허용 업무를 먼저 확인한다.
    public Handover(long ownerId, long initiatedBy, Long delegationId,
                    String handoverType, String situation, LocalDateTime now) {
        this.publicId = "ho_" + UUID.randomUUID();
        this.ownerId = ownerId;
        this.initiatedBy = initiatedBy;
        this.delegationId = delegationId;
        this.handoverType = Objects.requireNonNull(handoverType);
        this.situation = Objects.requireNonNull(situation);
        this.status = HandoverStatus.ACTIVE;
        this.startedAt = Objects.requireNonNull(now);
        this.createdAt = now;
    }

    public HandoverRecipient addRecipient(long contactId, String name, String phone, LocalDateTime now) {
        requireActive();
        HandoverRecipient recipient = new HandoverRecipient(this, contactId, name, phone, now);
        recipients.add(recipient);
        return recipient;
    }

    void requireActive() {
        if (status != HandoverStatus.ACTIVE) {
            throw new IllegalStateException("이미 종료된 인계입니다.");
        }
    }

    public void end(long actorId, LocalDateTime now) {
        requireActive();
        if (actorId != ownerId && actorId != initiatedBy) {
            throw new IllegalArgumentException("인계 종료 권한이 없습니다.");
        }
        endedAt = Objects.requireNonNull(now);
        endedBy = actorId;
        status = HandoverStatus.ENDED;
        recipients.forEach(recipient -> recipient.revokeAccess(now));
    }
}
