package com.lifekit.backend.idempotency.repository;

import com.lifekit.backend.idempotency.entity.IdempotencyActorType;
import com.lifekit.backend.idempotency.entity.IdempotencyKey;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface IdempotencyKeyRepository extends Repository<IdempotencyKey, Long> {

    void flush();

    // MySQL 고유 키로 선점한다. 중복 요청은 앞선 트랜잭션을 기다리고 최초 해시와 결과를 보존한다.
    @Modifying
    @Query(value = """
            INSERT INTO idempotency_keys
                (actor_type, actor_id, request_path, idempotency_key, request_hash, created_at)
            VALUES (:actorType, :actorId, :path, :key, :hash, UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE id = id
            """, nativeQuery = true)
    void claim(String actorType, long actorId, String path, String key, byte[] hash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select k from IdempotencyKey k
            where k.actorType = :actorType and k.actorId = :actorId
              and k.requestPath = :path and k.idempotencyKey = :key
            """)
    IdempotencyKey lockClaim(IdempotencyActorType actorType, long actorId, String path, String key);
}
