package com.lifekit.backend.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record VerifyRequest(

        @NotBlank
        @Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$")
        String challengeId,

        @NotBlank
        @Pattern(
                regexp = "^[0-9]{6}$",
                message = "인증번호는 6자리 숫자여야 합니다."
        )
        String code
) {
}
