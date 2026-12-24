package com.lifekit.backend.auth.kakao.dto;

import java.time.OffsetDateTime;

public record KakaoPendingResponse(
        String signupToken,
        OffsetDateTime expiresAt) {}
