package com.lifekit.backend.handover.repository;

import com.lifekit.backend.handover.entity.Handover;
import com.lifekit.backend.handover.entity.HandoverStatus;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface HandoverRepository extends JpaRepository<Handover, Long> {

    List<Handover> findAllByOwnerIdOrderByStartedAtDescIdDesc(Long ownerId);

    List<Handover> findAllByDelegationIdAndInitiatedByAndStatusOrderByStartedAtDescIdDesc(
            Long delegationId, Long initiatedBy, HandoverStatus status);

    boolean existsByOwnerIdAndStatus(Long ownerId, HandoverStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Handover> findByPublicId(String publicId);
}
