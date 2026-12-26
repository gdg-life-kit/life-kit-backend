package com.lifekit.backend.auth.dto;

import jakarta.validation.constraints.*;

public record SignupRequest(

        @NotBlank
        @Size(max = 30)
        String name,

        @NotBlank
        @Size(max = 512)
        String proofToken,

        @NotBlank
        @Size(min = 10, max = 128)
        String password,

        @NotNull
        @AssertTrue
        Boolean termsAccepted,

        @NotNull
        @AssertTrue
        Boolean privacyAccepted
) {
}
