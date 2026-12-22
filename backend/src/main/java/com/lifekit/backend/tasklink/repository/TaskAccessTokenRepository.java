package com.lifekit.backend.tasklink.repository;

import com.lifekit.backend.tasklink.entity.TaskAccessToken;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface TaskAccessTokenRepository extends Repository<TaskAccessToken, Long> {

    // 종료 처리와 같은 순서로 인계 → 업무를 잠근 뒤 발급 가능 여부를 다시 읽는다.
    @Query(value = """
            SELECT id FROM handovers WHERE status = 'ACTIVE' AND id = (
                SELECT r.handover_id FROM handover_recipients r
                JOIN handover_tasks t ON t.handover_recipient_id = r.id WHERE t.id = :taskId
            ) FOR UPDATE
            """, nativeQuery = true)
    Optional<Long> lockActiveHandover(long taskId);

    @Query(value = """
            SELECT share_until FROM handover_tasks
            WHERE id = :taskId AND access_revoked_at IS NULL AND status = 'PENDING'
            FOR UPDATE
            """, nativeQuery = true)
    Optional<LocalDateTime> lockPendingDeadline(long taskId);

    TaskAccessToken save(TaskAccessToken token);

    // 일괄 회수 직후에도 영속성 컨텍스트의 이전 엔티티 대신 DB의 유효 상태를 읽는다.
    record Access(long id, long handoverTaskId, LocalDateTime expiresAt, LocalDateTime revokedAt) {
        public boolean endedAt(LocalDateTime now) {
            return revokedAt != null || !now.isBefore(expiresAt);
        }
    }

    Optional<Access> findByTokenHash(String tokenHash);

    // LINK-03 열람 기록용 식별에만 사용한다. 업무 테이블을 조인하거나 상태로 거르지 않는다.
    @Query("select t.id from TaskAccessToken t where t.tokenHash = :tokenHash")
    Optional<Long> findIdForAccessLog(String tokenHash);

    interface CurrentAccess {
        String getTaskStatus();
        LocalDateTime getShareUntil();
        LocalDateTime getExpiresAt();
    }

    // 해시 조회 후 종료·회수가 커밋될 수 있다. 같은 업무와 토큰을 잠금 읽기로 다시 확인한다.
    // #21, #26의 참조 테이블에서 판정에 필요한 값만 읽고 생활 정보는 조회하지 않는다.
    @Query(value = """
            SELECT t.status AS taskStatus, t.share_until AS shareUntil, a.expires_at AS expiresAt
            FROM handovers h
            JOIN handover_recipients r ON r.handover_id = h.id
            JOIN handover_tasks t ON t.handover_recipient_id = r.id
            JOIN task_access_tokens a ON a.handover_task_id = t.id
            LEFT JOIN delegations d ON d.id = h.delegation_id
            WHERE a.id = :tokenId AND t.id = :taskId AND a.revoked_at IS NULL
              AND h.status = 'ACTIVE' AND t.access_revoked_at IS NULL
              AND ((h.delegation_id IS NULL AND h.initiated_by = h.owner_id)
                   OR (d.status = 'ACTIVE' AND d.owner_id = h.owner_id AND d.delegate_id = h.initiated_by))
            FOR SHARE
            """, nativeQuery = true)
    Optional<CurrentAccess> lockCurrentAccess(long tokenId, long taskId);

    // 같은 종료 이벤트가 반복되어도 최초 회수 시각과 업무 이력은 보존한다.
    @Modifying(flushAutomatically = true)
    @Query("""
            update TaskAccessToken t set t.revokedAt = :now
            where t.handoverTaskId in :taskIds and t.revokedAt is null
            """)
    int revokeByTaskIds(Collection<Long> taskIds, LocalDateTime now);
}
