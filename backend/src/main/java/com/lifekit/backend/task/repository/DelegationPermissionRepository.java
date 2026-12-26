package com.lifekit.backend.task.repository;

import com.lifekit.backend.task.entity.DelegationPermission;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DelegationPermissionRepository
        extends JpaRepository<DelegationPermission, Long> {

    List<DelegationPermission> findAllByTaskTemplateIdAndRevokedAtIsNull(
            Long taskTemplateId);

    List<DelegationPermission> findAllByDelegationIdAndRevokedAtIsNull(
            Long delegationId);

    boolean existsByDelegationIdAndTaskTemplateIdAndRevokedAtIsNull(
            Long delegationId, Long taskTemplateId);
}
