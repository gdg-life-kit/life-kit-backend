package com.lifekit.backend.handover.start.dto;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

public record Started(String handoverId, Status status, List<Request> requests) {

    public enum Status { ACTIVE }
    public enum TaskStatus { PENDING }
    public enum DeliveryStatus { QUEUED }

    public Started {
        if (!StartInput.validId(handoverId) || status == null || requests.isEmpty()) {
            throw new IllegalArgumentException("Invalid handover");
        }
        requests = List.copyOf(requests);
    }

    public record Request(String requestId, String title, String assigneeName, TaskStatus status,
                          DeliveryStatus deliveryStatus, OffsetDateTime expiresAt) {
        public Request {
            if (!StartInput.validId(requestId) || invalid(title, 50) || invalid(assigneeName, 30)
                    || status == null || deliveryStatus == null || expiresAt == null) {
                throw new IllegalArgumentException("Invalid handover request");
            }
        }

        // 재요청도 생성 당시의 응답이다. 현재 업무·문자 상태는 HAND-04에서 확인한다.
        public static Request initial(String id, String title, String name, LocalDateTime until) {
            return new Request(id, title, name, TaskStatus.PENDING, DeliveryStatus.QUEUED,
                    until.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Asia/Seoul")).toOffsetDateTime());
        }

        private static boolean invalid(String value, int limit) {
            return value == null || value.isBlank() || value.codePointCount(0, value.length()) > limit;
        }

        @Override
        public String toString() {
            return "Request[redacted]";
        }
    }

    @Override
    public String toString() {
        return "Started[count=" + requests.size() + "]";
    }
}
