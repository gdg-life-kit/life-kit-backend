package com.lifekit.backend.auth.dto;

import com.lifekit.backend.auth.entity.VerificationPurpose;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record ChallengeRequest(

        @NotBlank
        @Pattern(
                regexp = "^010[0-9]{8}$",
                message = "휴대폰 번호 형식을 확인해 주세요."
        )
        String phone,

        @NotNull
        VerificationPurpose purpose,
        @jakarta.validation.constraints.Size(max = 64) String delegationId
) {
    public ChallengeRequest(String phone, VerificationPurpose purpose) {
        this(phone, purpose, null);
    }
}
