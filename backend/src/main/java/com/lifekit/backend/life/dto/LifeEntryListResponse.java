package com.lifekit.backend.life.dto;

import java.util.List;

public record LifeEntryListResponse(
        List<LifeEntryResponse> items
) {}
