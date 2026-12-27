package com.lifekit.backend.auth.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

// UTC DATETIME(6)을 JDBC LocalDateTime으로 직접 읽고 써서 JVM 기본 시간대 변환을 피한다.
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "phone_verifications")
public class PhoneVerification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long boundUserId;
    private Long boundDelegationId;

    public void bind(Long userId, Long delegationId) {
        boundUserId = userId;
        boundDelegationId = delegationId;
    }

    @Column(name = "challenge_id",
            nullable = false, unique = true, length = 64)
    private String challengeId;

    @Column(name = "phone_number",
            nullable = false, length = 20)
    private String phoneNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private VerificationPurpose purpose;

    // 대리인 확인(#26)과 독립적으로 회원 관리 증표를 요청한 계정에 귀속한다.
    @Column(name = "account_user_id")
    private Long accountUserId;

    public void bindAccount(Long userId) {
        accountUserId = userId;
    }

    @Column(name = "code_hash")
    private String codeHash;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "send_count", nullable = false)
    private int sendCount;

    @Column(name = "send_window_started_at", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime sendWindowStartedAt;

    @Column(name = "expires_at", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime expiresAt;

    @Column(name = "verified_at")
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime verifiedAt;

    @Column(name = "proof_token_hash", unique = true)
    private String proofTokenHash;

    @Column(name = "proof_expires_at")
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime proofExpiresAt;

    @Column(name = "consumed_at")
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime consumedAt;

    @Column(name = "created_at", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime updatedAt;

    public PhoneVerification(
            String challengeId,
            String phoneNumber,
            VerificationPurpose purpose,
            String codeHash,
            LocalDateTime now,
            LocalDateTime expiresAt) {

        this.challengeId = challengeId;
        this.phoneNumber = phoneNumber;
        this.purpose = purpose;
        this.codeHash = codeHash;
        this.expiresAt = expiresAt;
        this.attemptCount = 0;
        this.sendCount = 1;
        this.sendWindowStartedAt = now;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public void resend(
            String challengeId,
            String codeHash,
            LocalDateTime now,
            LocalDateTime expiresAt) {

        if (!now.isBefore(sendWindowStartedAt.plusHours(1))) {
            this.sendCount = 0;
            this.sendWindowStartedAt = now;
        }

        this.challengeId = challengeId;
        this.codeHash = codeHash;
        this.expiresAt = expiresAt;
        this.attemptCount = 0;
        this.sendCount++;
        this.verifiedAt = null;
        this.proofTokenHash = null;
        this.proofExpiresAt = null;
        this.consumedAt = null;
        this.updatedAt = now;
    }

    public void increaseAttemptCount(LocalDateTime now) {
        this.attemptCount++;
        this.updatedAt = now;
    }

    public void verify(String proofTokenHash,
                       LocalDateTime proofExpiresAt,
                       LocalDateTime now) {

        this.verifiedAt = now;
        this.proofTokenHash = proofTokenHash;
        this.proofExpiresAt = proofExpiresAt;
        this.codeHash = null;
        this.updatedAt = now;
    }

    public void consume(LocalDateTime now) {
        this.consumedAt = now;
        this.updatedAt = now;
    }
}
