package com.lifekit.backend.tasklink.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "task_access_tokens")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TaskAccessToken {

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "handover_task_id", nullable = false, updatable = false)
    private long handoverTaskId;

    @Column(name = "token_hash", nullable = false, unique = true, updatable = false, length = 64)
    private String tokenHash;

    @Column(name = "expires_at", nullable = false, updatable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime expiresAt;

    @Column(name = "revoked_at")
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime revokedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime createdAt;

    public TaskAccessToken(long taskId, String hash, LocalDateTime expiresAt, LocalDateTime createdAt) {
        if (taskId <= 0 || hash == null || !SHA256_HEX.matcher(hash).matches()) {
            throw new IllegalArgumentException("업무 ID 또는 토큰 해시가 올바르지 않습니다.");
        }
        if (expiresAt == null || createdAt == null || !createdAt.isBefore(expiresAt)) {
            throw new IllegalArgumentException("공유 기한이 남은 업무만 토큰을 발급할 수 있습니다.");
        }
        this.handoverTaskId = taskId;
        this.tokenHash = hash;
        this.expiresAt = expiresAt;
        this.createdAt = createdAt;
    }
}
