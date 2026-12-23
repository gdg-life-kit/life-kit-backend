package com.lifekit.backend.handover.allowed.repository;

import com.lifekit.backend.handover.allowed.dto.AllowedTasksResponse.Item;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AllowedTaskRepository {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final JdbcTemplate jdbc;

    public record Connection(long id, boolean allowed, String ownerName, long settingsVersion) {
        @Override
        public String toString() {
            return "Connection[redacted]";
        }
    }

    public Optional<Connection> findConnection(String publicId, long memberId) {
        // HAND-01은 수락 후 본인 인증까지 끝난 ACTIVE 연결만 허용한다.
        // PENDING_VERIFICATION도 연결은 존재하므로 소유자 이름과 버전을 읽지 않고 403으로 구분한다.
        return jdbc.query("""
                SELECT d.id, u.id IS NOT NULL AS allowed, u.name,
                       CASE WHEN u.id IS NOT NULL THEN d.settings_version END AS settings_version
                FROM delegations d
                LEFT JOIN users u ON u.id = d.owner_id AND d.delegate_id = ?
                    AND d.owner_id <> d.delegate_id AND d.status = 'ACTIVE'
                WHERE d.public_id = ? AND CAST(d.public_id AS BINARY) = CAST(? AS BINARY)
                """, (rs, row) -> new Connection(rs.getLong("id"), rs.getBoolean("allowed"),
                rs.getString("name"), rs.getLong("settings_version")), memberId, publicId, publicId)
                .stream().findFirst();
    }

    public List<Item> findEligible(long delegationId, long memberId, LocalDateTime nowUtc) {
        // 재허용 이력이나 중복 권한이 있어도 업무당 한 건만 조회한다. 공개 항목 수는 선택 조건이 아니다.
        return jdbc.query("""
                SELECT t.public_id, t.title, c.name, s.share_until
                FROM delegations d
                JOIN task_templates t ON t.user_id = d.owner_id AND t.deleted_at IS NULL
                JOIN contacts c ON c.id = t.contact_id AND c.user_id = t.user_id
                JOIN task_share_settings s ON s.task_template_id = t.id
                WHERE d.id = ? AND d.delegate_id = ? AND d.status = 'ACTIVE'
                  AND s.share_until > ?
                  AND EXISTS (
                      SELECT 1 FROM delegation_permissions p
                      WHERE p.delegation_id = d.id AND p.task_template_id = t.id AND p.revoked_at IS NULL
                  )
                ORDER BY t.id
                """, (rs, row) -> {
            // #31은 마지막 열람 가능일 다음 날 한국 시간 자정을 UTC로 저장한다.
            var until = rs.getObject("share_until", LocalDateTime.class);
            var endDate = until.atOffset(ZoneOffset.UTC).atZoneSameInstant(SEOUL).toLocalDate().minusDays(1);
            return new Item(rs.getString("public_id"), rs.getString("title"), rs.getString("name"), endDate);
        }, delegationId, memberId, nowUtc);
    }
}
