package com.lifekit.backend.delegation.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record DelegationInviteRequest(
        @NotBlank
        @Pattern(regexp = "^010[0-9]{8}$")
        String phone
) {}
