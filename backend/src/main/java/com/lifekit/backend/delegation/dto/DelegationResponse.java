package com.lifekit.backend.delegation.dto;

import com.lifekit.backend.delegation.entity.DelegationStatus;

public record DelegationResponse(
        String delegationId,
        String ownerName,
        String delegateName,
        String direction,
        DelegationStatus status
) {}
