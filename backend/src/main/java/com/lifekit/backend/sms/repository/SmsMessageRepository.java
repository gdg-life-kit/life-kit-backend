package com.lifekit.backend.sms.repository;

import com.lifekit.backend.sms.entity.SmsMessage;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface SmsMessageRepository extends Repository<SmsMessage, Long> {

    SmsMessage save(SmsMessage message);

    // 대리인이 요청해도 담당자를 지정한 사람은 인계의 소유자다.
    @Query(value = """
            SELECT u.name FROM handover_tasks t
            JOIN handover_recipients r ON r.id = t.handover_recipient_id
            JOIN handovers h ON h.id = r.handover_id
            JOIN users u ON u.id = h.owner_id
            WHERE t.id = :taskId
            """, nativeQuery = true)
    Optional<String> findOwnerName(long taskId);

    Optional<SmsMessage> findById(long id);

    @Query("""
            select m.id from SmsMessage m
            where m.status = QUEUED and m.nextRetryAt <= :now
            order by m.nextRetryAt, m.id
            """)
    List<Long> findDueIds(LocalDateTime now, Limit limit);

    // 응답 유실과 선점 후 서버 중단은 재발송 대상에서 제외하고 제공자 조회용 시도 번호만 노출한다.
    interface PendingAttempt {
        long getId();
        int getRetryCount();
    }

    @Query("""
            select m.id as id, m.retryCount as retryCount from SmsMessage m
            where m.status = QUEUED and m.nextRetryAt is null
              and m.lastAttemptAt is not null and (m.failureCode = UNKNOWN or m.lastAttemptAt <= :cutoff)
              and (m.nextConfirmationAt is null or m.nextConfirmationAt <= :now)
              and m.id > :afterId
            order by m.id
            """)
    List<PendingAttempt> findUnconfirmed(LocalDateTime cutoff, LocalDateTime now, long afterId, Limit limit);

    // 선점된 건과 접수 미확정 건은 next_retry_at이 없다. 종료 시에는 발송 대기만 잠근다.
    @Query(value = """
            SELECT m.* FROM handover_recipients r
            JOIN handover_tasks t ON t.handover_recipient_id = r.id
            JOIN sms_messages m ON m.handover_task_id = t.id
            WHERE r.handover_id = :handoverId AND m.message_type = 'TASK_REQUEST'
              AND m.status = 'QUEUED' AND m.next_retry_at IS NOT NULL
            ORDER BY m.id FOR UPDATE OF m
            """, nativeQuery = true)
    List<SmsMessage> lockPendingForHandover(long handoverId);

    // 종료와 같은 순서로 인계를 먼저 잠근다. 외부 호출 뒤에는 종료 여부를 다시 읽는다.
    @Query(value = """
            SELECT status FROM handovers WHERE id = (
                SELECT r.handover_id FROM sms_messages m
                JOIN handover_tasks t ON t.id = m.handover_task_id
                JOIN handover_recipients r ON r.id = t.handover_recipient_id
                WHERE m.id = :messageId
            ) FOR UPDATE
            """, nativeQuery = true)
    Optional<String> lockHandoverStatus(long messageId);

    // 인계를 잠근 뒤 해당 업무의 최신 기한을 읽는다. 결과 저장 중에는 만료 처리가 끼어들지 않는다.
    @Query(value = """
            SELECT t.share_until FROM handover_tasks t
            JOIN sms_messages m ON m.handover_task_id = t.id
            WHERE m.id = :messageId FOR UPDATE OF t
            """, nativeQuery = true)
    Optional<LocalDateTime> lockShareUntil(long messageId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from SmsMessage m where m.id = :id")
    Optional<SmsMessage> lockById(long id);
}
