package com.lifekit.backend.preview.dto;

import java.time.OffsetDateTime;

// LINK-01은 수락 여부와 관계없이 동일한 다섯 필드만 공개한다.
public record PreviewResponse(String requestId, String ownerName, String title,
                              Status status, OffsetDateTime expiresAt) {

    public enum Status {
        PENDING, ACCEPTED, IN_PROGRESS, COMPLETED, REJECTED
    }

    @Override
    public String toString() {
        return "PreviewResponse[redacted]";
    }
}
