package com.lifekit.backend.auth.dto;

import com.lifekit.backend.user.entity.AccountType;

public record ProfileResponse(
        String userId,
        String name,
        String phoneMasked,
        AccountType accountType
) {
}
