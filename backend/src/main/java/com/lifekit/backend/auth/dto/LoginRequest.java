package com.lifekit.backend.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record LoginRequest(
        @NotBlank
        @Pattern(regexp = "^010[0-9]{8}$")
        String phone,

        @NotBlank
        @Size(min = 10, max = 128)
        String password
) {}
