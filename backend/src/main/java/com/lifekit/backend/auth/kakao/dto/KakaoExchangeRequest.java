package com.lifekit.backend.auth.kakao.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.Set;

public record KakaoExchangeRequest(
        @NotBlank
        @Size(max = 2048)
        String code,

        @NotBlank
        @Size(max = 512)
        String state) {

    private static final Set<String> FIELDS = Set.of(
            "code", "state");

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static KakaoExchangeRequest fromJson(Map<String, Object> body) {
        if (!FIELDS.containsAll(body.keySet())) {
            throw new IllegalArgumentException("Unexpected Kakao request field");
        }
        return new KakaoExchangeRequest(
                (String) body.get("code"),
                (String) body.get("state"));
    }
}
