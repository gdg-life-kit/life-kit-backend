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

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DelegationStatus status;

    @Column(name = "settings_version", nullable = false)
    private Long settingsVersion;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public Delegation(User owner, User delegate) {
        this.publicId = "dl_" + UUID.randomUUID();
        this.owner = owner;
        this.delegate = delegate;
        this.status = DelegationStatus.PENDING;
        this.settingsVersion = 1L;
        this.createdAt = LocalDateTime.now(ZoneOffset.UTC);
        this.updatedAt = this.createdAt;
    }

    public void accept() {
        this.status = DelegationStatus.ACTIVE;
        this.updatedAt = LocalDateTime.now(ZoneOffset.UTC);
    }

    public void reject() {
        this.status = DelegationStatus.REJECTED;
        this.updatedAt = LocalDateTime.now(ZoneOffset.UTC);
    }

    public void revoke() {
        this.status = DelegationStatus.REVOKED;
        increaseSettingsVersion();
    }

    public void increaseSettingsVersion() {
        this.settingsVersion++;
        this.updatedAt = LocalDateTime.now(ZoneOffset.UTC);
    }
}
