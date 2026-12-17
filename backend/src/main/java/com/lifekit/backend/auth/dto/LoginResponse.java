package com.lifekit.backend.auth.dto;

import java.time.OffsetDateTime;

public record LoginResponse(
        String accessToken,
        OffsetDateTime expiresAt,
        ProfileResponse member
) {}
