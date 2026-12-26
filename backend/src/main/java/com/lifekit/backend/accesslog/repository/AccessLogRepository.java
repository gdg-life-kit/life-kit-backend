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

    interface HistoryRow {
        String getHandoverId();
        String getRequestId();
        String getTitle();
        String getAssigneeName();
        LocalDateTime getAccessedAt();
        int getSucceeded();
    }

    // 종료·연결 해제 후에도 인계 본인만 조회한다. 현재 연락처 대신 인계 당시의 지정 담당자를 사용한다.
    @Query(value = """
            SELECT h.public_id AS handoverId, t.public_id AS requestId, t.title AS title,
                   r.recipient_name AS assigneeName, l.accessed_at AS accessedAt, l.success + 0 AS succeeded
            FROM handovers h
            JOIN handover_recipients r ON r.handover_id = h.id
            JOIN handover_tasks t ON t.handover_recipient_id = r.id
            JOIN access_logs l ON l.handover_task_id = t.id
            WHERE h.owner_id = :ownerId AND l.action = 'READ_SHARED_INFO'
            ORDER BY l.accessed_at DESC, l.id DESC
            LIMIT :rowCount OFFSET :startRow
            """, nativeQuery = true)
    List<HistoryRow> findOwnerHistory(long ownerId, int rowCount, long startRow);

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

    // DEL-04는 연결을 잠근 채 인계를 종료한다. 같은 순서로 잠가 인계와 연결 간 교착을 막는다.
    default Optional<Target> lockTarget(long tokenId) {
        lockDelegation(tokenId);
        return lockHandover(tokenId).flatMap(id -> lockTargetInHandover(tokenId, id));
    }

    // 본인 인계에는 연결이 없다. 잠금 후 권한 판단은 lockTargetInHandover에서 수행한다.
    @Query(value = """
            SELECT id FROM delegations WHERE id = (
                SELECT h.delegation_id FROM task_access_tokens k
                JOIN handover_tasks t ON t.id = k.handover_task_id
                JOIN handover_recipients r ON r.id = t.handover_recipient_id
                JOIN handovers h ON h.id = r.handover_id
                WHERE k.id = :tokenId
            ) FOR SHARE
            """, nativeQuery = true)
    Optional<Long> lockDelegation(long tokenId);

    // 하위 쿼리는 인계 ID만 찾는다. 종료된 인계도 거부 이력을 남기기 위해 조회한다.
    @Query(value = """
            SELECT id FROM handovers WHERE id = (
                SELECT r.handover_id FROM task_access_tokens k
                JOIN handover_tasks t ON t.id = k.handover_task_id
                JOIN handover_recipients r ON r.id = t.handover_recipient_id
                WHERE k.id = :tokenId
            ) FOR SHARE
            """, nativeQuery = true)
    Optional<Long> lockHandover(long tokenId);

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
            WHERE k.id = :tokenId AND h.id = :handoverId
            FOR SHARE
            """, nativeQuery = true)
    Optional<Target> lockTargetInHandover(long tokenId, long handoverId);
}
