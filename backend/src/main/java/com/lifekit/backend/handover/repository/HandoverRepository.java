package com.lifekit.backend.handover.repository;

import com.lifekit.backend.handover.entity.Handover;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface HandoverRepository extends JpaRepository<Handover, Long> {

    // HAND-03: 한 회원이 소유자와 대리인 두 역할을 겸할 수 있다.
    @Query("""
            select h from Handover h
            where h.ownerId = :memberId
               or (h.initiatedBy = :memberId and h.status = ACTIVE
                   and h.delegationId in :activeDelegationIds)
            order by h.startedAt desc, h.id desc
            """)
    List<Handover> findVisibleTo(long memberId, Set<Long> activeDelegationIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from Handover h where h.delegationId = :delegationId and h.status = ACTIVE")
    Optional<Handover> findActiveForRevocation(long delegationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Handover> findByPublicId(String publicId);
}
