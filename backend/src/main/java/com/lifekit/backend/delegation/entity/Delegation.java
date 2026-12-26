package com.lifekit.backend.delegation.entity;

import com.lifekit.backend.user.entity.User;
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
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "delegations")
public class Delegation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "public_id", nullable = false, unique = true, length = 64)
    private String publicId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id", nullable = false)
    private User owner;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "delegate_id", nullable = false)
    private User delegate;

    @Column(name = "delegate_name", nullable = false, length = 50)
    private String delegateName;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private DelegationRelationship relationship;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DelegationStatus status;

    @Column(name = "settings_version", nullable = false)
    private Long settingsVersion;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "responded_at")
    private LocalDateTime respondedAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public Delegation(
            User owner,
            User delegate,
            String delegateName,
            DelegationRelationship relationship) {

        this.publicId = "dl_" + UUID.randomUUID();
        this.owner = owner;
        this.delegate = delegate;
        this.delegateName = delegateName;
        this.relationship = relationship;
        this.status = DelegationStatus.PENDING;
        this.settingsVersion = 1L;
        this.createdAt = LocalDateTime.now(ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.MICROS);
        this.updatedAt = this.createdAt;
    }

    public void awaitVerification() {
        respond(DelegationStatus.PENDING_VERIFICATION);
    }

    public void confirm() {
        if (status != DelegationStatus.PENDING_VERIFICATION) {
            throw new IllegalStateException("인증 대기 상태가 아닙니다.");
        }
        status = DelegationStatus.ACTIVE;
        updatedAt = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    public void accept() {
        respond(DelegationStatus.ACTIVE);
    }

    public void reject() {
        respond(DelegationStatus.REJECTED);
    }

    private void respond(DelegationStatus targetStatus) {

        if (status != DelegationStatus.PENDING) {
            throw new IllegalStateException("이미 처리된 연결 요청입니다.");
        }

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.MICROS);

        this.status = targetStatus;

        if (this.respondedAt == null) {
            this.respondedAt = now;
        }

        this.updatedAt = now;
    }

    public void revoke() {
        this.status = DelegationStatus.REVOKED;
        increaseSettingsVersion();
    }

    public void increaseSettingsVersion() {
        this.settingsVersion++;
        this.updatedAt = LocalDateTime.now(ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.MICROS);
    }
}
