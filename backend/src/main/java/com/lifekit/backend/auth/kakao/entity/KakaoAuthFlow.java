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
@Table(name = "kakao_auth_flows")
public class KakaoAuthFlow {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "cookie_hash", nullable = false, unique = true, length = 64)
    private String cookieHash;

    @Column(name = "state_hash", nullable = false, unique = true, length = 64)
    private String stateHash;

    @Column(name = "created_at", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime createdAt;

    @Column(name = "expires_at", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime expiresAt;

    @Column(name = "consumed_at")
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime consumedAt;

    public KakaoAuthFlow(
            String cookieHash,
            String stateHash,
            LocalDateTime createdAt,
            LocalDateTime expiresAt) {

        this.cookieHash = cookieHash;
        this.stateHash = stateHash;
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
