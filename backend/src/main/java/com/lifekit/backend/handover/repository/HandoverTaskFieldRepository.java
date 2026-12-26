package com.lifekit.backend.handover.repository;

import com.lifekit.backend.handover.entity.HandoverTaskField;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface HandoverTaskFieldRepository extends JpaRepository<HandoverTaskField, Long> {

    // LIFE-03: 수락 대기 중인 항목도 인계에 포함되어 있으면 종료 전까지 수정할 수 없다.
    @Query("""
            select count(f) > 0 from HandoverTaskField f
            where f.lifeEntryId = :lifeEntryId and f.handoverTask.recipient.handover.status = ACTIVE
            """)
    boolean isInActiveHandover(long lifeEntryId);

    // LINK-03: 호출자가 검증한 토큰의 업무 ID로만 조회한다. 만료 처리 작업보다 먼저 차단한다.
    @Query("""
            select f from HandoverTaskField f join f.handoverTask t
            where t.id = :taskId and t.recipient.handover.status = ACTIVE
              and t.status in (ACCEPTED, IN_PROGRESS, COMPLETED)
              and t.accessRevokedAt is null and t.shareUntil > :nowUtc
            order by f.id
            """)
    List<HandoverTaskField> findReadableForTask(long taskId, LocalDateTime nowUtc);
}
