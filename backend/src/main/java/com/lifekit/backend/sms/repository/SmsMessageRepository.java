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

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from SmsMessage m where m.id = :id")
    Optional<SmsMessage> lockById(long id);
}
