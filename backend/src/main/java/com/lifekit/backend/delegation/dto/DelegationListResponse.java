package com.lifekit.backend.delegation.dto;

import java.util.List;

public record DelegationListResponse(
        List<DelegationResponse> items
) {}
