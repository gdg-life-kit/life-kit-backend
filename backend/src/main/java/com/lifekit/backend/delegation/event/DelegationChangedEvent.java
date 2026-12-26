package com.lifekit.backend.delegation.event;

import com.lifekit.backend.delegation.entity.DelegationStatus;

public record DelegationChangedEvent(
        Long delegationId,
        String delegationPublicId,
        Long ownerId,
        Long delegateId,
        DelegationStatus status,
        Long actorId) {}
