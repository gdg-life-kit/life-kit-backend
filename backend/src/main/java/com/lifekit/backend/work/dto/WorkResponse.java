package com.lifekit.backend.work.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.OffsetDateTime;
import java.util.List;

// LINK-04와 같은 Work 계약이다. #50 통합 시 공통 DTO로 합친다.
public record WorkResponse(String requestId, String title, Status status, OffsetDateTime expiresAt,
                           List<SharedField> sharedInfo, List<Entry> records) {
    public enum Status { ACCEPTED, IN_PROGRESS, COMPLETED }
    public enum Type { NOTE, COMPLETE }

    public WorkResponse {
        sharedInfo = List.copyOf(sharedInfo);
        records = List.copyOf(records);
    }

    public record SharedField(String label, String value) {
        public SharedField {
            checkText(label, 50);
            checkText(value, 1000);
        }

        @Override
        public String toString() {
            return "SharedField[redacted]";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Entry(Type type, String note, OffsetDateTime createdAt) {
        public Entry {
            if (type == Type.NOTE || note != null) {
                checkText(note, 500);
            }
        }

        @Override
        public String toString() {
            return "Entry[redacted]";
        }
    }

    private static void checkText(String text, int limit) {
        if (text == null || text.isEmpty() || text.codePointCount(0, text.length()) > limit) {
            throw new IllegalArgumentException("Invalid work field");
        }
    }

    @Override
    public String toString() {
        return "WorkResponse[status=" + status + "]";
    }
}
