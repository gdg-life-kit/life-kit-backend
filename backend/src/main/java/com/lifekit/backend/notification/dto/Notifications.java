package com.lifekit.backend.notification.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lifekit.backend.notification.entity.NotificationType;
import java.time.OffsetDateTime;
import java.util.List;

public record Notifications(List<Item> items) {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Item(String notificationId, NotificationType type, String title, String message,
                       OffsetDateTime createdAt, boolean read, String delegationId,
                       String handoverId, String taskId) {
    }
}
