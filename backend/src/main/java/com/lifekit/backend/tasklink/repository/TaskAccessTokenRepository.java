package com.lifekit.backend.tasklink.repository;

import com.lifekit.backend.tasklink.entity.TaskAccessToken;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface TaskAccessTokenRepository extends Repository<TaskAccessToken, Long>, TaskLinkTimeQueries {

    // 종료 처리와 같은 순서로 인계 → 업무를 잠근 뒤 발급 가능 여부를 다시 읽는다.
    @Query(value = """
            SELECT id FROM handovers WHERE status = 'ACTIVE' AND id = (
                SELECT r.handover_id FROM handover_recipients r
                JOIN handover_tasks t ON t.handover_recipient_id = r.id WHERE t.id = :taskId
            ) FOR UPDATE
            """, nativeQuery = true)
    Optional<Long> lockActiveHandover(long taskId);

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

    @Getter
    @RequiredArgsConstructor
    class CurrentAccess {
        private final String taskStatus;
        private final LocalDateTime shareUntil;
        private final LocalDateTime expiresAt;
    }

    // 같은 종료 이벤트가 반복되어도 최초 회수 시각과 업무 이력은 보존한다.
    @Modifying(flushAutomatically = true)
    @Query("""
            update TaskAccessToken t set t.revokedAt = :now
            where t.handoverTaskId in :taskIds and t.revokedAt is null
            """)
    int revokeByTaskIds(Collection<Long> taskIds, LocalDateTime now);

    // 완료·거절·만료 업무도 포함한다. 이전에 교체 또는 회수한 토큰의 최초 회수 시각은 유지한다.
    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE task_access_tokens a
            JOIN handover_tasks t ON t.id = a.handover_task_id
            JOIN handover_recipients r ON r.id = t.handover_recipient_id
            SET a.revoked_at = :endedAt
            WHERE r.handover_id = :handoverId AND a.revoked_at IS NULL
            """, nativeQuery = true)
    int revokeByHandoverId(long handoverId, LocalDateTime endedAt);
}
