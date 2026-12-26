package com.lifekit.backend.life.dto;

import com.lifekit.backend.life.entity.LifeCategory;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record LifeEntryRequest(
        @NotNull
        LifeCategory category,

        @NotBlank
        @Size(max = 50)
        String label,

        @NotBlank
        @Size(max = 1000)
        String value
) {}
