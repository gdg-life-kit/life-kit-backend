package com.lifekit.backend.handover.list.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record HandoverListResponse(List<Summary> items) {

    public HandoverListResponse {
        items = List.copyOf(items);
    }

    public enum Status { ACTIVE, ENDED }
    public enum Role { OWNER, DELEGATE }

    public record Summary(String handoverId, String ownerName, Status status,
                          OffsetDateTime startedAt, Role myRole) {
        public Summary {
            // DB의 이름 길이와 시작 시각 제약이 API보다 느슨하다. 잘못된 이력을 임의로 보정하지 않는다.
            if (handoverId == null || !handoverId.matches("[A-Za-z0-9_-]{1,64}")
                    || ownerName == null || ownerName.isBlank()
                    || ownerName.codePointCount(0, ownerName.length()) > 30
                    || status == null || startedAt == null || myRole == null) {
                throw new IllegalArgumentException("Invalid handover summary");
            }
        }

        @Override
        public String toString() {
            return "Summary[status=" + status + ", myRole=" + myRole + "]";
        }
    }

    @Override
    public String toString() {
        return "HandoverListResponse[count=" + items.size() + "]";
    }
}
