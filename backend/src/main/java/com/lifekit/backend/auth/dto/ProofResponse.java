package com.lifekit.backend.auth.dto;

import java.time.OffsetDateTime;

public record ProofResponse(
        String proofToken,
        OffsetDateTime expiresAt
) {
}
