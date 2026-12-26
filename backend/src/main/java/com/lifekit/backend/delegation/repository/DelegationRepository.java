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

    // 업무 목록에 표시할 현재 연결만 조회한다. 권한을 변경할 때는 별도의 쓰기 잠금을 사용한다.
    Optional<Delegation> findOneByOwnerIdAndStatus(Long ownerId, DelegationStatus status);

    Optional<Delegation> findOneByPublicId(String publicId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Delegation> findByPublicId(String publicId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Delegation> findByOwnerIdAndStatus(
            Long ownerId, DelegationStatus status);
}
