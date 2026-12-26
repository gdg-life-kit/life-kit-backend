package com.lifekit.backend.handover.detail.repository;

import com.lifekit.backend.handover.detail.dto.HandoverDetailResponse.DeliveryStatus;
import com.lifekit.backend.handover.detail.dto.HandoverDetailResponse.Entry;
import com.lifekit.backend.handover.detail.dto.HandoverDetailResponse.RecordType;
import com.lifekit.backend.handover.detail.dto.HandoverDetailResponse.Request;
import com.lifekit.backend.handover.detail.dto.HandoverDetailResponse.TaskStatus;
import com.lifekit.backend.sms.entity.SmsDeliveryStatus;
import com.lifekit.backend.sms.entity.SmsMessageType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class HandoverDetailRepository {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final JdbcTemplate jdbc;

    public record Header(long id, boolean allowed, String ownerName, String status, OffsetDateTime startedAt) {
        @Override
        public String toString() {
            return "Header[redacted]";
        }
    }

    public Optional<Header> findHeader(String publicId, long memberId) {
        // #21 canView 및 #56과 같은 범위다. 이전 연결이 해제된 뒤 같은 사람끼리 재연결해도 허용하지 않는다.
        return jdbc.query("""
                SELECT h.id, h.status, h.started_at, u.name,
                       (h.owner_id = ? OR (h.status = 'ACTIVE' AND h.initiated_by = ?
                           AND d.id IS NOT NULL)) AS allowed
                FROM handovers h
                JOIN users u ON u.id = h.owner_id
                LEFT JOIN delegations d ON d.id = h.delegation_id AND d.owner_id = h.owner_id
                    AND d.delegate_id = h.initiated_by AND d.status = 'ACTIVE'
                WHERE h.public_id = ?
                """, (rs, row) -> new Header(rs.getLong("id"), rs.getBoolean("allowed"), rs.getString("name"),
                rs.getString("status"), seoul(rs, "started_at")), memberId, memberId, publicId).stream().findFirst();
    }

    public List<Request> findRequests(long handoverId) {
        var records = findRecords(handoverId);
        // 문자 행이 없어도 업무를 누락시키지 않는다. 발송 상태가 없으면 불완전한 응답 전체를 차단한다.
        return jdbc.query("""
                SELECT t.id, t.public_id, t.title, r.recipient_name, t.status, t.share_until,
                       s.status AS delivery_status
                FROM handover_recipients r
                JOIN handover_tasks t ON t.handover_recipient_id = r.id
                LEFT JOIN sms_messages s ON s.handover_task_id = t.id AND s.message_type = ?
                WHERE r.handover_id = ?
                ORDER BY t.id
                """, (rs, row) -> new Request(rs.getString("public_id"), rs.getString("title"),
                rs.getString("recipient_name"), TaskStatus.valueOf(rs.getString("status")),
                deliveryStatus(rs.getString("delivery_status")), seoul(rs, "share_until"),
                records.getOrDefault(rs.getLong("id"), List.of())), SmsMessageType.TASK_REQUEST.name(), handoverId);
    }

    private Map<Long, List<Entry>> findRecords(long handoverId) {
        // 담당자 한 명이 여러 업무를 맡을 수 있으므로 업무 ID로 묶는다.
        Map<Long, List<Entry>> records = new HashMap<>();
        jdbc.query("""
                SELECT l.handover_task_id, l.record_type, l.content, l.created_at
                FROM handover_recipients r
                JOIN handover_tasks t ON t.handover_recipient_id = r.id
                JOIN task_progress_logs l ON l.handover_task_id = t.id
                WHERE r.handover_id = ?
                ORDER BY l.handover_task_id, l.created_at, l.id
                """, rs -> {
            var entry = new Entry(RecordType.valueOf(rs.getString("record_type")),
                    rs.getString("content"), seoul(rs, "created_at"));
            records.computeIfAbsent(rs.getLong("handover_task_id"), key -> new ArrayList<>()).add(entry);
        }, handoverId);
        return records;
    }

    private static DeliveryStatus deliveryStatus(String value) {
        if (value == null) {
            throw new IllegalArgumentException("Missing task request SMS");
        }
        // 재시도 대기와 접수 미확정은 #32가 QUEUED로 유지한다. 업무 응답이나 실패 코드로 추정하지 않는다.
        return switch (SmsDeliveryStatus.valueOf(value)) {
            case QUEUED -> DeliveryStatus.QUEUED;
            case SENT -> DeliveryStatus.SENT;
            case FAILED -> DeliveryStatus.FAILED;
        };
    }

    private static OffsetDateTime seoul(ResultSet rs, String column) throws SQLException {
        var utc = rs.getObject(column, LocalDateTime.class);
        return utc == null ? null : utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(SEOUL).toOffsetDateTime();
    }
}
