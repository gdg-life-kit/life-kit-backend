package com.lifekit.backend.auth.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.lifekit.backend.auth.entity.VerificationPurpose;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.Map;
import java.util.Set;

public record ChallengeRequest(

        @NotBlank
        @Pattern(
                regexp = "^010[0-9]{8}$",
                message = "휴대폰 번호 형식을 확인해 주세요."
        )
        String phone,

        @NotNull
        VerificationPurpose purpose,

        @Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$")
        String delegationId
) {
    public ChallengeRequest(String phone, VerificationPurpose purpose) {
        this(phone, purpose, null);
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static ChallengeRequest fromJson(Map<String, Object> body) {
        boolean confirm = "DELEGATION_CONFIRM".equals(body.get("purpose"));
        var required = confirm ? Set.of("phone", "purpose", "delegationId") : Set.of("phone", "purpose");
        if (!(body.get("purpose") instanceof String) || !body.keySet().equals(required) || (confirm && body.get("delegationId") == null)) {
            throw new IllegalArgumentException("Invalid challenge fields");
        }
        return new ChallengeRequest((String) body.get("phone"),
                VerificationPurpose.valueOf((String) body.get("purpose")), (String) body.get("delegationId"));
    }
}
