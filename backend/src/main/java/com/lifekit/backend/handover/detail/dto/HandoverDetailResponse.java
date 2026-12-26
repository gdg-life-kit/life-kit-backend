package com.lifekit.backend.handover.detail.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.regex.Pattern;

public record HandoverDetailResponse(String handoverId, String ownerName, Status status,
                                     OffsetDateTime startedAt, List<Request> requests) {

    public enum Status { ACTIVE, ENDED }
    public enum TaskStatus { PENDING, ACCEPTED, IN_PROGRESS, COMPLETED, REJECTED, EXPIRED, REVOKED }
    public enum DeliveryStatus { QUEUED, SENT, FAILED }
    public enum RecordType { NOTE, COMPLETE }

    private static final Pattern PUBLIC_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    public static boolean validId(String id) {
        return id != null && PUBLIC_ID.matcher(id).matches();
    }

    public HandoverDetailResponse {
        if (!validId(handoverId) || requests.isEmpty()) {
            throw new IllegalArgumentException("Invalid handover");
        }
        checkText(ownerName, 30);
        if (status == null || startedAt == null) {
            throw new IllegalArgumentException("Missing handover data");
        }
        requests = List.copyOf(requests);
    }

    public record Request(String requestId, String title, String assigneeName, TaskStatus status,
                          DeliveryStatus deliveryStatus, OffsetDateTime expiresAt, List<Entry> records) {
        public Request {
            if (!validId(requestId)) {
                throw new IllegalArgumentException("Invalid request");
            }
            checkText(title, 50);
            checkText(assigneeName, 30);
            if (status == null || deliveryStatus == null || expiresAt == null) {
                throw new IllegalArgumentException("Missing request data");
            }
            records = List.copyOf(records);
        }

        @Override
        public String toString() {
            return "Request[status=" + status + ", deliveryStatus=" + deliveryStatus + "]";
        }
    }

    // #50·#54와 같은 응답 형식으로 완료 메모가 없을 때만 note를 생략한다.
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Entry(RecordType type, String note, OffsetDateTime createdAt) {
        public Entry {
            if (type == null || createdAt == null) {
                throw new IllegalArgumentException("Missing record data");
            }
            if (type == RecordType.NOTE || note != null) {
                checkText(note, 500);
            }
        }

        @Override
        public String toString() {
            return "Entry[type=" + type + "]";
        }
    }

    private static void checkText(String text, int limit) {
        if (text == null || text.isBlank() || text.codePointCount(0, text.length()) > limit) {
            throw new IllegalArgumentException("Invalid handover field");
        }
    }

    @Override
    public String toString() {
        return "HandoverDetailResponse[status=" + status + ", count=" + requests.size() + "]";
    }
}
