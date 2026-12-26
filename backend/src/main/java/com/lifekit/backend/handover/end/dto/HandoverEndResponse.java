package com.lifekit.backend.handover.end.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record HandoverEndResponse(String handoverId, Status status, OffsetDateTime endedAt,
                                  List<String> clearedTaskIds) {
    public enum Status { ENDED }

    public HandoverEndResponse {
        clearedTaskIds = List.copyOf(clearedTaskIds);
    }

    @Override
    public String toString() {
        return "HandoverEndResponse[status=" + status + ", cleared=" + clearedTaskIds.size() + "]";
    }
}
