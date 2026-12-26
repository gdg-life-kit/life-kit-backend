package com.lifekit.backend.life.dto;

import com.lifekit.backend.life.entity.LifeCategory;

public record LifeEntryResponse(
        String entryId,
        LifeCategory category,
        String label,
        String value
) {}
