package com.lifekit.backend.sms.service;

import static com.lifekit.backend.sms.entity.SmsMessage.StopReason.*;

import com.lifekit.backend.sms.entity.SmsMessage.StopReason;
import com.lifekit.backend.sms.sender.SmsSender;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class JdbcSmsDispatchGuard implements SmsDispatchGuard {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public JdbcSmsDispatchGuard(JdbcTemplate jdbc, ObjectProvider<Clock> clocks) {
        this.jdbc = jdbc;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    @Override
    public Optional<StopReason> stopReason(SmsSender.Attempt attempt) {
        // 수신 번호는 DB 안에서 일치 여부만 확인한다. 인계 당시의 업무 사본과 현재 연결을 함께 본다.
        return jdbc.queryForObject("""
                SELECT h.status AS handover_status, t.status AS task_status, t.share_until,
                       t.access_revoked_at, m.recipient_phone_number = r.recipient_phone_number AS same_phone,
                       CASE WHEN h.delegation_id IS NULL THEN h.initiated_by = h.owner_id
                            ELSE d.status = 'ACTIVE' AND d.owner_id = h.owner_id
                                 AND d.delegate_id = h.initiated_by END AS allowed
                FROM sms_messages m
                JOIN handover_tasks t ON t.id = m.handover_task_id
                JOIN handover_recipients r ON r.id = t.handover_recipient_id
                JOIN handovers h ON h.id = r.handover_id
                LEFT JOIN delegations d ON d.id = h.delegation_id
                WHERE m.id = ? AND m.retry_count + 1 = ? AND m.status = 'QUEUED'
                  AND m.next_retry_at IS NULL AND m.failure_code IS NULL
                """, (row, index) -> {
            if (!"ACTIVE".equals(row.getString("handover_status"))) {
                return Optional.of(HANDOVER_ENDED);
            }
            if (!row.getBoolean("allowed")) {
                return Optional.of(DELEGATION_ENDED);
            }
            var deadline = row.getObject("share_until", LocalDateTime.class);
            if (deadline == null || !LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).isBefore(deadline)) {
                return Optional.of(SHARE_EXPIRED);
            }
            if (row.getTimestamp("access_revoked_at") != null) {
                return Optional.of(ACCESS_REVOKED);
            }
            if (!"PENDING".equals(row.getString("task_status"))) {
                return Optional.of(ALREADY_DECIDED);
            }
            if (!row.getBoolean("same_phone")) {
                return Optional.of(RECIPIENT_MISMATCH);
            }
            return Optional.empty();
        }, attempt.messageId(), attempt.number());
    }
}
