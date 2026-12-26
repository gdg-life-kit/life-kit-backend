package com.lifekit.backend.idempotency.service;

import static com.lifekit.backend.idempotency.service.IdempotencyException.Code.INVALID_INPUT;

import tools.jackson.databind.JsonNode;

public final class IdempotencyHeader {

    private final String key;

    private IdempotencyHeader(String key) {
        this.key = key;
    }

    public static IdempotencyHeader from(String[] values) {
        // 중복 헤더와 프록시가 쉼표로 합친 헤더 모두 거부한다. 첫 값만 선택하지 않는다.
        if (values == null || values.length != 1) {
            throw new IdempotencyException(INVALID_INPUT);
        }
        return new IdempotencyHeader(IdempotencyRequest.normalizeKey(values[0]));
    }

    // 인증된 주체와 검증한 DTO로만 구성한다. 대상 경로와 키를 클라이언트 본문에서 추출하지 않는다.
    public IdempotencyRequest start(long memberId, String delegationId, JsonNode body) {
        return IdempotencyRequest.start(memberId, delegationId, key, body);
    }

    public IdempotencyRequest end(long memberId, String handoverId) {
        return IdempotencyRequest.end(memberId, handoverId, key);
    }

    public IdempotencyRequest progress(long tokenId, JsonNode body) {
        return IdempotencyRequest.progress(tokenId, key, body);
    }

    @Override
    public String toString() {
        return "[REDACTED]";
    }
}
