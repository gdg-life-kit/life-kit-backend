package com.lifekit.backend.delegation.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lifekit.backend.delegation.entity.DelegationRelationship;
import com.lifekit.backend.delegation.entity.DelegationStatus;
import java.time.OffsetDateTime;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record DelegationResponse(
        String delegationId,
        String ownerName,
        String delegateName,
        String direction,
        DelegationStatus status,
        DelegationRelationship relationship,
        OffsetDateTime requestedAt,
        OffsetDateTime respondedAt) {}
