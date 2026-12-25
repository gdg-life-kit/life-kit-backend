package com.lifekit.backend.delegation.repository;

import com.lifekit.backend.delegation.entity.Delegation;
import com.lifekit.backend.delegation.entity.DelegationStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface DelegationRepository
        extends JpaRepository<Delegation, Long> {

    boolean existsByOwnerIdAndStatusIn(
            Long ownerId,
            Collection<DelegationStatus> statuses);

    List<Delegation> findAllByOwnerIdOrDelegateIdOrderByIdDesc(
            Long ownerId,
            Long delegateId);

    Optional<Delegation> findOneByOwnerIdAndStatus(Long ownerId, DelegationStatus status);

    Optional<Delegation> findOneByPublicId(String publicId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Delegation> findByPublicId(String publicId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Delegation> findByOwnerIdAndStatus(
            Long ownerId, DelegationStatus status);
}
