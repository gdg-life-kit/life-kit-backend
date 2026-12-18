package com.lifekit.backend.auth.kakao.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record KakaoSignupRequest(
        @NotBlank
        @Size(max = 1024)
        String signupToken,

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
        Boolean privacyAccepted) {}
