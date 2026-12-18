package com.lifekit.backend.task.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lifekit.backend.task.entity.TaskCategory;
import java.time.LocalDate;
import java.util.List;

public record TaskResponse(
        String taskId,
        TaskCategory category,
        String title,
        String assigneeName,
        String assigneePhone,
        List<String> sharedEntryIds,
        boolean allowDelegate,

        @JsonInclude(JsonInclude.Include.ALWAYS)
        LocalDate shareEndDate) {}
