package com.lifekit.backend.progress.dto;

import static com.lifekit.backend.progress.service.ProgressException.Code.INVALID_INPUT;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.lifekit.backend.progress.service.ProgressException;
import tools.jackson.databind.JsonNode;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProgressRequest(Type type, String note) {

    public enum Type { NOTE, COMPLETE }

    public ProgressRequest {
        // #21과 같은 유니코드 문자 수 기준을 사용한다. 키 비교를 위해 메모 공백은 그대로 보존한다.
        if (type == null || (type == Type.NOTE && note == null)
                || (note != null && (note.isBlank() || note.codePointCount(0, note.length()) > 500))) {
            throw new ProgressException(INVALID_INPUT);
        }
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static ProgressRequest from(JsonNode body) {
        // COMPLETE의 note 생략과 명시적인 null을 구분하고 추가 입력 필드를 차단한다.
        if (body == null || !body.isObject() || !body.path("type").isString()
                || body.size() != (body.has("note") ? 2 : 1)
                || (body.has("note") && !body.get("note").isString())) {
            throw new ProgressException(INVALID_INPUT);
        }
        Type type = switch (body.get("type").asString()) {
            case "NOTE" -> Type.NOTE;
            case "COMPLETE" -> Type.COMPLETE;
            default -> throw new ProgressException(INVALID_INPUT);
        };
        return new ProgressRequest(type, body.has("note") ? body.get("note").asString() : null);
    }

    @Override
    public String toString() {
        return "ProgressRequest[type=" + type + "]";
    }
}
