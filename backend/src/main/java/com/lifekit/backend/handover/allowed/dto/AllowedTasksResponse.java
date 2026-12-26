package com.lifekit.backend.handover.allowed.dto;

import java.time.LocalDate;
import java.util.List;
import java.util.regex.Pattern;

public record AllowedTasksResponse(String ownerName, String delegationId, long settingsVersion, List<Item> items) {

    private static final Pattern PUBLIC_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    public static boolean validId(String value) {
        return value != null && PUBLIC_ID.matcher(value).matches();
    }

    public AllowedTasksResponse {
        if (!validId(delegationId) || settingsVersion < 1) {
            throw new IllegalArgumentException("Invalid delegation data");
        }
        checkText(ownerName, 30);
        items = List.copyOf(items);
    }

    public record Item(String taskId, String title, String assigneeName, LocalDate shareEndDate) {
        public Item {
            if (!validId(taskId) || shareEndDate == null) {
                throw new IllegalArgumentException("Invalid task data");
            }
            checkText(title, 50);
            checkText(assigneeName, 30);
        }

        @Override
        public String toString() {
            return "Item[redacted]";
        }
    }

    private static void checkText(String value, int limit) {
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > limit) {
            throw new IllegalArgumentException("Invalid task field");
        }
    }

    @Override
    public String toString() {
        return "AllowedTasksResponse[count=" + items.size() + "]";
    }
}
