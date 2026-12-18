package com.lifekit.backend.tasklink.repository;

import com.lifekit.backend.tasklink.entity.TaskAccessToken;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface TaskAccessTokenRepository extends Repository<TaskAccessToken, Long> {

    TaskAccessToken save(TaskAccessToken token);

    // 일괄 회수 직후에도 영속성 컨텍스트의 이전 엔티티 대신 DB의 유효 상태를 읽는다.
    record Access(long handoverTaskId, LocalDateTime expiresAt, LocalDateTime revokedAt) {
        public boolean endedAt(LocalDateTime now) {
            return revokedAt != null || !now.isBefore(expiresAt);
        }
    }

    Optional<Access> findByTokenHash(String tokenHash);

    // 같은 종료 이벤트가 반복되어도 최초 회수 시각과 업무 이력은 보존한다.
    @Modifying(flushAutomatically = true)
    @Query("""
            update TaskAccessToken t set t.revokedAt = :now
            where t.handoverTaskId in :taskIds and t.revokedAt is null
            """)
    int revokeByTaskIds(Collection<Long> taskIds, LocalDateTime now);
}
