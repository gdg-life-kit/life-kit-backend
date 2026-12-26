package com.lifekit.backend.auth.kakao.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.Set;

public record KakaoLinkRequest(
        @NotBlank @Size(max = 1024) String signupToken,
        @NotBlank @Size(max = 512) String proofToken,
        @NotBlank @Size(min = 10, max = 128) String password,
        @AssertTrue boolean consent) {

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static KakaoLinkRequest fromJson(Map<String, Object> body) {
        if (!body.keySet().equals(Set.of("signupToken", "proofToken", "password", "consent"))
                || !(body.get("signupToken") instanceof String signup)
                || !(body.get("proofToken") instanceof String proof)
                || !(body.get("password") instanceof String password)
                || !Boolean.TRUE.equals(body.get("consent"))) {
            throw new IllegalArgumentException("Invalid link request");
        }
        return new KakaoLinkRequest(signup, proof, password, true);
    }

    @Override
    public String toString() {
        return "KakaoLinkRequest[redacted]";
    }
}
