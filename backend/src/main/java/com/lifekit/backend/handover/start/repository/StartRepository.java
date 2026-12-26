package com.lifekit.backend.handover.start.repository;

import com.lifekit.backend.handover.start.dto.Started;
import com.lifekit.backend.handover.start.repository.StartSourceRepository.Link;
import com.lifekit.backend.handover.start.repository.StartSourceRepository.Task;
import com.lifekit.backend.handover.start.service.SnapshotCipher.Encrypted;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class StartRepository {

    private final JdbcTemplate jdbc;

    public void lockParticipants(Link link) {
        // 활성 인계가 아직 없을 때도 같은 본인의 요청은 이 행에서 직렬화한다.
        // 서로를 대리하는 경우에도 두 회원 FK의 잠금 순서가 뒤집히지 않도록 ID 순으로 잠근다.
        jdbc.queryForList("SELECT id FROM users WHERE id IN (?, ?) ORDER BY id FOR UPDATE",
                Long.class, link.ownerId(), link.delegateId());
    }

    public boolean active(long ownerId) {
        return !jdbc.queryForList("SELECT id FROM handovers WHERE active_owner_id = ? FOR SHARE",
                Long.class, ownerId).isEmpty();
    }

    public long create(Link link, String publicId, LocalDateTime now) {
        return insert("""
                INSERT INTO handovers
                    (public_id, owner_id, initiated_by, delegation_id, handover_type, situation,
                     status, started_at, created_at)
                VALUES (?, ?, ?, ?, 'DELEGATE', 'EMERGENCY', 'ACTIVE', ?, ?)
                """, publicId, link.ownerId(), link.delegateId(), link.id(), now, now);
    }

    public long recipient(long handoverId, Task task, LocalDateTime now) {
        return insert("""
                INSERT INTO handover_recipients
                    (handover_id, contact_id, recipient_name, recipient_phone_number, created_at)
                VALUES (?, ?, ?, ?, ?)
                """, handoverId, task.contactId(), task.name(), task.phone(), now);
    }

    public long request(long recipientId, String publicId, Task task, LocalDateTime now) {
        return insert("""
                INSERT INTO handover_tasks
                    (public_id, handover_recipient_id, task_template_id, title, description, status,
                     share_until, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'PENDING', ?, ?, ?)
                """, publicId, recipientId, task.id(), task.title(), task.description(), task.until(), now, now);
    }

    public void snapshot(long taskId, long entryId, String uid, Encrypted encrypted) {
        jdbc.update("""
                INSERT INTO handover_task_fields
                    (handover_task_id, life_entry_id, snapshot_uid, label_ciphertext, value_ciphertext)
                VALUES (?, ?, ?, ?, ?)
                """, taskId, entryId, uid, encrypted.label(), encrypted.value());
    }

    // #40의 결과 ID가 동일 회원·연결의 진행 중 인계에 속할 때만 최초 사본을 읽는다.
    public Optional<String> activeResult(long id, Link link) {
        return jdbc.queryForList("""
                SELECT public_id FROM handovers WHERE id = ? AND owner_id = ? AND initiated_by = ?
                  AND delegation_id = ? AND status = 'ACTIVE' FOR SHARE
                """, String.class, id, link.ownerId(), link.delegateId(), link.id()).stream().findFirst();
    }

    public List<Started.Request> initialRequests(long id) {
        return jdbc.query("""
                SELECT t.public_id, t.title, r.recipient_name, t.share_until
                FROM handover_recipients r JOIN handover_tasks t ON t.handover_recipient_id = r.id
                WHERE r.handover_id = ? ORDER BY t.id FOR SHARE
                """, (rs, row) -> Started.Request.initial(rs.getString("public_id"), rs.getString("title"),
                rs.getString("recipient_name"), rs.getObject("share_until", LocalDateTime.class)), id);
    }

    private long insert(String sql, Object... args) {
        var keys = new GeneratedKeyHolder();
        int changed = jdbc.update(connection -> {
            var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            return statement;
        }, keys);
        Number key = keys.getKey();
        if (changed != 1 || key == null) {
            throw new IllegalStateException("Missing generated key");
        }
        return key.longValue();
    }
}
