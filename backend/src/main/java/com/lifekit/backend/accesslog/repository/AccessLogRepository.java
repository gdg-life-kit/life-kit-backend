package com.lifekit.backend.accesslog.repository;

import com.lifekit.backend.accesslog.entity.AccessLog;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface AccessLogRepository extends Repository<AccessLog, Long> {

    AccessLog saveAndFlush(AccessLog log);

    List<AccessLog> findAllByHandoverTaskIdOrderByAccessedAtDescIdDesc(long handoverTaskId);

    interface Target {
        long getTaskId();
        String getHandoverStatus();
        int getConnectionValid();
        String getTaskStatus();
        LocalDateTime getExpiresAt();
        LocalDateTime getShareUntil();
        LocalDateTime getRevokedAt();
        LocalDateTime getAccessRevokedAt();
    }

    // #29에서 식별된 내부 토큰 ID만 기준으로 업무를 찾는다. 종료·회수와 경합하면 잠금 후 상태를 읽는다.
    // 해제된 연결도 결과에 남겨야 식별 가능한 거부 요청에 실패 기록을 남길 수 있다.
    @Query(value = """
            SELECT t.id AS taskId, h.status AS handoverStatus, t.status AS taskStatus,
                   CASE WHEN h.delegation_id IS NULL AND h.initiated_by = h.owner_id THEN 1
                        WHEN d.status = 'ACTIVE' AND d.owner_id = h.owner_id
                             AND d.delegate_id = h.initiated_by THEN 1
                        ELSE 0 END AS connectionValid,
                   k.expires_at AS expiresAt, t.share_until AS shareUntil,
                   k.revoked_at AS revokedAt, t.access_revoked_at AS accessRevokedAt
            FROM task_access_tokens k
            JOIN handover_tasks t ON t.id = k.handover_task_id
            JOIN handover_recipients r ON r.id = t.handover_recipient_id
            JOIN handovers h ON h.id = r.handover_id
            LEFT JOIN delegations d ON d.id = h.delegation_id
            WHERE k.id = :tokenId
            FOR SHARE
            """, nativeQuery = true)
    Optional<Target> lockTarget(long tokenId);
}
