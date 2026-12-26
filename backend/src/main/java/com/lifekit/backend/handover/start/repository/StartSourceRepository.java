package com.lifekit.backend.handover.start.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class StartSourceRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public record Link(long id, long ownerId, long delegateId, String status, long version) {}

    public record Task(long id, String publicId, long contactId, String name, String phone,
                       String title, String description, LocalDateTime until) {
        @Override
        public String toString() {
            return "Task[redacted]";
        }
    }

    public record SourceField(long taskId, long entryId, long ownerId, String publicId,
                              String labelCiphertext, String valueCiphertext) {
        @Override
        public String toString() {
            return "SourceField[redacted]";
        }
    }

    public Optional<Link> lockLink(String publicId) {
        // 대소문자를 구분하지 않는 연결 테이블에서도 경로의 공개 ID가 정확히 일치해야 한다.
        return jdbc.query("""
                SELECT id, owner_id, delegate_id, status, settings_version FROM delegations
                WHERE public_id = :id AND CAST(public_id AS BINARY) = CAST(:id AS BINARY) FOR UPDATE
                """, Map.of("id", publicId), (rs, row) -> new Link(rs.getLong("id"), rs.getLong("owner_id"),
                rs.getLong("delegate_id"), rs.getString("status"), rs.getLong("settings_version")))
                .stream().findFirst();
    }

    public List<Task> lockTasks(Link link, List<String> ids) {
        // #62와 같은 소유·권한 조건이다. 기한은 별도로 검사해 비허용 업무와 만료 업무를 구분한다.
        return jdbc.query("""
                SELECT t.id, t.public_id, t.contact_id, t.title, t.description, c.name, c.phone_number, s.share_until
                FROM task_templates t
                JOIN contacts c ON c.id = t.contact_id AND c.user_id = t.user_id
                LEFT JOIN task_share_settings s ON s.task_template_id = t.id
                WHERE t.user_id = :owner AND t.deleted_at IS NULL AND t.public_id IN (:ids)
                  AND EXISTS (SELECT 1 FROM delegation_permissions p
                              WHERE p.delegation_id = :link AND p.task_template_id = t.id
                                AND p.revoked_at IS NULL FOR SHARE)
                ORDER BY t.id FOR SHARE
                """, Map.of("owner", link.ownerId(), "link", link.id(), "ids", ids),
                (rs, row) -> new Task(rs.getLong("id"), rs.getString("public_id"), rs.getLong("contact_id"),
                        rs.getString("name"), rs.getString("phone_number"), rs.getString("title"),
                        rs.getString("description"), rs.getObject("share_until", LocalDateTime.class)));
    }

    public List<SourceField> lockFields(List<Long> taskIds) {
        // 잘못 연결된 타인 항목은 누락시키지 않고 서비스에서 전체 요청을 거부한다.
        return jdbc.query("""
                SELECT s.task_template_id, f.life_entry_id, e.owner_id, e.public_id,
                       e.label_ciphertext, e.value_ciphertext
                FROM task_share_settings s
                JOIN task_share_fields f ON f.share_setting_id = s.id
                LEFT JOIN life_entries e ON e.id = f.life_entry_id
                WHERE s.task_template_id IN (:ids)
                ORDER BY s.task_template_id, f.life_entry_id FOR SHARE
                """, Map.of("ids", taskIds), (rs, row) -> new SourceField(rs.getLong("task_template_id"),
                rs.getLong("life_entry_id"), rs.getLong("owner_id"), rs.getString("public_id"),
                rs.getString("label_ciphertext"), rs.getString("value_ciphertext")));
    }
}
