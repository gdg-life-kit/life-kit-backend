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

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from SmsMessage m where m.id = :id")
    Optional<SmsMessage> lockById(long id);
}
