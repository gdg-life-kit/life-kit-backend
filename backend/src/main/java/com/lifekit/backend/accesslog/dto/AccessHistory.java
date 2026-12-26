package com.lifekit.backend.accesslog.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record AccessHistory(List<Item> items, boolean hasNext) {
    public record Item(String handoverId, String requestId, String title, String assigneeName,
                       OffsetDateTime accessedAt, boolean success) {
        @Override
        public String toString() {
            return "AccessHistory.Item[redacted]";
        }
    }
}
