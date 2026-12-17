package com.lifekit.backend.auth.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record DelegateAuthRequest(
        @NotBlank
        @Size(max = 30)
        String name,

        @NotBlank
        @Size(max = 512)
        String proofToken,

        @NotNull
        @AssertTrue
        Boolean termsAccepted,

        @NotNull
        @AssertTrue
        Boolean privacyAccepted
) {}
