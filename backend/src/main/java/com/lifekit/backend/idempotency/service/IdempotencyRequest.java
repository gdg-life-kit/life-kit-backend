package com.lifekit.backend.idempotency.service;

import static com.lifekit.backend.idempotency.entity.IdempotencyActorType.*;
import static com.lifekit.backend.idempotency.service.IdempotencyException.Code.INVALID_INPUT;

import com.lifekit.backend.idempotency.entity.IdempotencyActorType;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class IdempotencyRequest {

    private static final Pattern RESOURCE_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    enum Operation { START, END, PROGRESS }

    final Operation operation;
    final String resourceId;
    final IdempotencyActorType actorType;
    final long actorId;
    final String path;
    final String key;
    private final byte[] hash;

    private IdempotencyRequest(Operation operation, long actorId, String resourceId,
                               String key, byte[] body) {
        if (actorId <= 0) {
            throw new IdempotencyException(INVALID_INPUT);
        }
        this.operation = operation;
        this.actorType = operation == Operation.PROGRESS ? TASK_LINK : MEMBER;
        this.resourceId = resourceId;
        this.actorId = actorId;
        this.path = switch (operation) {
            case START -> "/api/v1/delegations/" + resource(resourceId) + "/handovers";
            case END -> "/api/v1/handovers/" + resource(resourceId) + "/end";
            case PROGRESS -> "/api/v1/guest/request/records";
        };
        this.key = normalizeKey(key);
        try {
            this.hash = MessageDigest.getInstance("SHA-256").digest(body);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", e);
        }
    }

    public static IdempotencyRequest start(long memberId, String delegationId, String key, JsonNode body) {
        return new IdempotencyRequest(Operation.START, memberId, delegationId, key, normalize(body));
    }

    public static IdempotencyRequest end(long memberId, String handoverId, String key) {
        // HAND-05는 본문 없이 실제 인계 ID가 포함된 경로로 요청을 구분한다.
        return new IdempotencyRequest(Operation.END, memberId, handoverId, key, new byte[0]);
    }

    // LINK-04의 주체는 검증된 task_access_tokens.id다. 업무 ID나 토큰 원문을 사용하지 않는다.
    public static IdempotencyRequest progress(long tokenId, String key, JsonNode body) {
        return new IdempotencyRequest(Operation.PROGRESS, tokenId, null, key, normalize(body));
    }

    byte[] hash() {
        return hash.clone();
    }

    // UUID.fromString은 축약 표기도 받아들이므로 HTTP와 내부 호출 모두 표준 길이부터 확인한다.
    static String normalizeKey(String value) {
        if (value == null || !UUID_PATTERN.matcher(value).matches()) {
            throw new IdempotencyException(INVALID_INPUT);
        }
        return UUID.fromString(value).toString();
    }

    private static String resource(String id) {
        if (id == null || !RESOURCE_ID.matcher(id).matches()) {
            throw new IdempotencyException(INVALID_INPUT);
        }
        return id;
    }

    private static byte[] normalize(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw new IdempotencyException(INVALID_INPUT);
        }
        // v0.3의 StartInput과 Progress는 최상위에만 객체가 있다. 배열 순서와 메모 내부 공백은 유지한다.
        var fields = new TreeMap<String, JsonNode>();
        body.properties().forEach(field -> fields.put(field.getKey(), field.getValue()));
        return JSON.writeValueAsBytes(fields);
    }
}
