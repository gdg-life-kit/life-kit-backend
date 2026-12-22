package com.lifekit.backend.auth.kakao.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.Set;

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
        Boolean privacyAccepted) {

    private static final Set<String> FIELDS = Set.of(
            "signupToken", "name", "proofToken", "termsAccepted", "privacyAccepted");

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static KakaoSignupRequest fromJson(Map<String, Object> body) {
        if (!FIELDS.containsAll(body.keySet())) {
            throw new IllegalArgumentException("Unexpected Kakao request field");
        }
        return new KakaoSignupRequest(
                (String) body.get("signupToken"),
                (String) body.get("name"),
                (String) body.get("proofToken"),
                (Boolean) body.get("termsAccepted"),
                (Boolean) body.get("privacyAccepted"));
    }
}
