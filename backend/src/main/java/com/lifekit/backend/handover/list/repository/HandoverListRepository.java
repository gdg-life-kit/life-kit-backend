package com.lifekit.backend.handover.list.repository;

import com.lifekit.backend.handover.list.dto.HandoverListResponse.Role;
import com.lifekit.backend.handover.list.dto.HandoverListResponse.Status;
import com.lifekit.backend.handover.list.dto.HandoverListResponse.Summary;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class HandoverListRepository {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final JdbcTemplate jdbc;

    public List<Summary> findVisibleTo(long memberId) {
        // #21의 조회 범위를 유지하며 소유자 이름과 활성 연결을 한 문장에서 확인한다.
        // 연결 해제 후에도 소유자 이력은 남고, 재연결된 대리인은 이전 연결의 인계를 볼 수 없다.
        return jdbc.query("""
                SELECT h.public_id, u.name, h.status, h.started_at,
                       CASE WHEN h.owner_id = ? THEN 'OWNER' ELSE 'DELEGATE' END AS my_role
                FROM handovers h
                JOIN users u ON u.id = h.owner_id
                LEFT JOIN delegations d ON d.id = h.delegation_id
                    AND d.owner_id = h.owner_id AND d.delegate_id = h.initiated_by
                    AND d.status = 'ACTIVE'
                WHERE h.owner_id = ?
                   OR (h.initiated_by = ? AND h.status = 'ACTIVE' AND d.id IS NOT NULL)
                ORDER BY h.started_at DESC, h.id DESC
                """, (rs, row) -> {
            var start = rs.getObject("started_at", LocalDateTime.class);
            return new Summary(rs.getString("public_id"), rs.getString("name"),
                    Status.valueOf(rs.getString("status")),
                    start == null ? null : start.atOffset(ZoneOffset.UTC).atZoneSameInstant(SEOUL).toOffsetDateTime(),
                    Role.valueOf(rs.getString("my_role")));
        }, memberId, memberId, memberId);
    }
}
