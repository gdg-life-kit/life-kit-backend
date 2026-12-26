package com.lifekit.backend.task.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import tools.jackson.databind.JsonNode;

public record TaskPermissionRequest(
        @NotBlank @Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$") String delegationId,
        @NotNull @Positive Long settingsVersion,
        @NotNull Boolean allowDelegate) {

    // 명시적인 선택만 허용한다. 숫자나 문자열을 boolean으로 자동 변환하지 않는다.
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static TaskPermissionRequest from(JsonNode body) {
        if (!body.isObject() || body.size() != 3 || !body.path("delegationId").isString()
                || !body.path("settingsVersion").isIntegralNumber()
                || !body.path("settingsVersion").canConvertToLong()
                || !body.path("allowDelegate").isBoolean()) {
            throw new IllegalArgumentException("Invalid task permission request");
        }
        return new TaskPermissionRequest(body.get("delegationId").asString(),
                body.get("settingsVersion").asLong(), body.get("allowDelegate").asBoolean());
    }
}
