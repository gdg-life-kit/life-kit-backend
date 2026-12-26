package com.lifekit.backend.delegation.dto;

import com.lifekit.backend.delegation.entity.DelegationRelationship;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record DelegationInviteRequest(
        @NotBlank
        @Size(max = 50)
        String name,

        @NotBlank
        @Pattern(regexp = "^010[0-9]{8}$")
        String phone,

        DelegationRelationship relationship) {}
