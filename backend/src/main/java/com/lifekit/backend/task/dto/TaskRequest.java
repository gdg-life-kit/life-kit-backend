package com.lifekit.backend.task.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.lifekit.backend.task.entity.TaskCategory;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;

public record TaskRequest(
        @NotNull
        TaskCategory category,

        @NotBlank
        @Size(max = 50)
        String title,

        @NotBlank
        @Size(max = 30)
        String assigneeName,

        @NotBlank
        @Pattern(regexp = "^010[0-9]{8}$")
        String assigneePhone,

        @NotEmpty
        List<
                @NotBlank
                @Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$")
                        String> sharedEntryIds,

        @NotNull
        Boolean allowDelegate,

        @JsonProperty(required = true)
        LocalDate shareEndDate) {}
