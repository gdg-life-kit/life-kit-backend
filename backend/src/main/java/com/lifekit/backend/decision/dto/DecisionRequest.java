package com.lifekit.backend.decision.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

public record DecisionRequest(@NotNull Decision decision) {

    // LINK-02는 decision만 허용한다. 전역 Jackson 설정과 무관하게 추가 필드와 숫자 enum을 거부한다.
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static DecisionRequest from(JsonNode body) {
        if (body == null || !body.isObject() || body.size() != 1 || !body.path("decision").isString()) {
            throw new IllegalArgumentException("업무 응답 형식을 확인해 주세요.");
        }
        return switch (body.get("decision").asString()) {
            case "ACCEPT" -> new DecisionRequest(Decision.ACCEPT);
            case "REJECT" -> new DecisionRequest(Decision.REJECT);
            default -> throw new IllegalArgumentException("수락 또는 거절을 선택해 주세요.");
        };
    }
}
