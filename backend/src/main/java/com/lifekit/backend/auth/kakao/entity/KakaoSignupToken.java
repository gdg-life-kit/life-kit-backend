package com.lifekit.backend.auth.kakao.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "kakao_signup_tokens")
public class KakaoSignupToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Column(name = "kakao_user_id", nullable = false)
    private Long kakaoUserId;

    @Column(name = "created_at", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime createdAt;

    @Column(name = "expires_at", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime expiresAt;

    @Column(name = "consumed_at")
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime consumedAt;

    public KakaoSignupToken(
            String tokenHash,
            Long kakaoUserId,
            LocalDateTime createdAt,
            LocalDateTime expiresAt) {

        this.tokenHash = tokenHash;
        this.kakaoUserId = kakaoUserId;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public boolean isAvailable(LocalDateTime now) {
        return consumedAt == null && now.isBefore(expiresAt);
    }

    public void consume(LocalDateTime now) {
        this.consumedAt = now;
    }
}
