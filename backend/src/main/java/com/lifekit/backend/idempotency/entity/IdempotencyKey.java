package com.lifekit.backend.idempotency.entity;

import jakarta.persistence.*;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.OptionalLong;

@Entity
@Table(name = "idempotency_keys")
public class IdempotencyKey {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16, updatable = false)
    private IdempotencyActorType actorType;

    @Column(nullable = false, updatable = false)
    private long actorId;

    @Column(nullable = false, updatable = false)
    private String requestPath;

    @Column(nullable = false, updatable = false, columnDefinition = "CHAR(36)")
    private String idempotencyKey;

    @Column(nullable = false, updatable = false, columnDefinition = "BINARY(32)")
    private byte[] requestHash;

    private Long resultHandoverId;
    private Long resultProgressLogId;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    protected IdempotencyKey() {}

    public boolean matches(byte[] hash) {
        return MessageDigest.isEqual(requestHash, hash);
    }

    public OptionalLong resultId() {
        Long result = actorType == IdempotencyActorType.MEMBER ? resultHandoverId : resultProgressLogId;
        return result == null ? OptionalLong.empty() : OptionalLong.of(result);
    }

    // 응답 본문에는 공유 정보가 포함될 수 있으므로 결과를 다시 읽을 내부 ID만 보관한다.
    public void complete(long resultId) {
        if (resultId <= 0) {
            throw new IllegalArgumentException("저장된 결과 ID가 필요합니다.");
        }
        if (resultId().isPresent()) {
            throw new IllegalStateException("이미 처리된 요청입니다.");
        }
        if (actorType == IdempotencyActorType.MEMBER) {
            resultHandoverId = resultId;
        } else {
            resultProgressLogId = resultId;
        }
    }
}
