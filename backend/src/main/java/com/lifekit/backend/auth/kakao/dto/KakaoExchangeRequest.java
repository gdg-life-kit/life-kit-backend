package com.lifekit.backend.auth.kakao.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record KakaoExchangeRequest(
        @NotBlank
        @Size(max = 2048)
        String code,

        @NotBlank
        @Size(max = 512)
        String state) {}
