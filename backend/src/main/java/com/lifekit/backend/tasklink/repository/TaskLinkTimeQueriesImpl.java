package com.lifekit.backend.tasklink.repository;

import com.lifekit.backend.tasklink.repository.TaskAccessTokenRepository.CurrentAccess;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

class TaskLinkTimeQueriesImpl implements TaskLinkTimeQueries {

    // 조회와 쓰기 사전 검사가 같은 인계·대리인·업무 조건을 사용한다.
    private static final String CURRENT_ACCESS = """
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
            """;

    private final JdbcClient jdbc;

    TaskLinkTimeQueriesImpl(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // UTC 기준 DATETIME(6)을 Timestamp로 거치면 JVM과 JDBC 시간대 차이만큼 기한이 이동할 수 있다.
    @Override
    public Optional<LocalDateTime> lockPendingDeadline(long taskId) {
        return jdbc.sql("""
                SELECT share_until FROM handover_tasks
                WHERE id = :taskId AND access_revoked_at IS NULL AND status = 'PENDING'
                FOR UPDATE
                """)
                .param("taskId", taskId)
                .query((row, index) -> row.getObject("share_until", LocalDateTime.class))
                .optional();
    }

    // 수락·거절과 진행 기록은 이후 업무를 배타 잠금하므로 공유 잠금을 먼저 잡지 않는다.
    @Override
    public Optional<CurrentAccess> findAccessForWrite(long tokenId, long taskId) {
        return currentAccess(CURRENT_ACCESS, tokenId, taskId);
    }

    @Override
    public Optional<CurrentAccess> lockCurrentAccess(long tokenId, long taskId) {
        return currentAccess(CURRENT_ACCESS + " FOR SHARE", tokenId, taskId);
    }

    private Optional<CurrentAccess> currentAccess(String sql, long tokenId, long taskId) {
        return jdbc.sql(sql)
                .param("tokenId", tokenId)
                .param("taskId", taskId)
                .query((row, index) -> new CurrentAccess(row.getString("taskStatus"),
                        row.getObject("shareUntil", LocalDateTime.class),
                        row.getObject("expiresAt", LocalDateTime.class)))
                .optional();
    }
}
