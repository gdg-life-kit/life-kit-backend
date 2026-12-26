package com.lifekit.backend.accesslog.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "access_logs")
public class AccessLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "handover_task_id", nullable = false)
    private long handoverTaskId;

    @Column(name = "access_token_id")
    private Long accessTokenId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private AccessAction action;

    @Column(nullable = false)
    private boolean success;

    @Column(name = "accessed_at", nullable = false)
    private LocalDateTime accessedAt;

    // 원문, 요청 본문, 예외 메시지를 받을 수 없도록 기록 항목을 한정한다.
    public AccessLog(long taskId, long tokenId, boolean success, LocalDateTime accessedAtUtc) {
        if (taskId <= 0 || tokenId <= 0) {
            throw new IllegalArgumentException("업무와 토큰의 내부 ID가 필요합니다.");
        }
        this.handoverTaskId = taskId;
        this.accessTokenId = tokenId;
        this.action = AccessAction.READ_SHARED_INFO;
        this.success = success;
        this.accessedAt = Objects.requireNonNull(accessedAtUtc);
    }
}
