package com.lifekit.backend.task.dto;

public record TaskPermissionResponse(
        String taskId, String delegationId, long settingsVersion, boolean allowDelegate) {}
