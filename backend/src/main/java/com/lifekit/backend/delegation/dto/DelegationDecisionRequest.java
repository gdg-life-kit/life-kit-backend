package com.lifekit.backend.delegation.dto;

import jakarta.validation.constraints.NotNull;

public record DelegationDecisionRequest(
        @NotNull
        Decision decision
) {

    public enum Decision {
        ACCEPT,
        REJECT
    }
}
