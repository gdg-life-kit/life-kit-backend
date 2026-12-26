package com.lifekit.backend.auth.dto;

import java.time.OffsetDateTime;

public record ChallengeResponse(
        String challengeId,
        OffsetDateTime expiresAt
) {
}
