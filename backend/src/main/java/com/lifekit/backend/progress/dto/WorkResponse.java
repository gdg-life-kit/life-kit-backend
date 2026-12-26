package com.lifekit.backend.progress.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.OffsetDateTime;
import java.util.List;

public record WorkResponse(String requestId, String title, Status status, OffsetDateTime expiresAt,
                           List<SharedField> sharedInfo, List<Entry> records) {

    public enum Status { ACCEPTED, IN_PROGRESS, COMPLETED }

    public WorkResponse {
        sharedInfo = List.copyOf(sharedInfo);
        records = List.copyOf(records);
    }

    public record SharedField(String label, String value) {
        @Override
        public String toString() {
            return "SharedField[REDACTED]";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Entry(ProgressRequest.Type type, String note, OffsetDateTime createdAt) {
        @Override
        public String toString() {
            return "Entry[type=" + type + "]";
        }
    }

    @Override
    public String toString() {
        return "WorkResponse[status=" + status + "]";
    }
}
