package com.lifekit.backend.handover.start.dto;

import static com.lifekit.backend.handover.start.service.StartException.Code.INVALID_INPUT;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.lifekit.backend.handover.start.service.StartException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

public record StartInput(long settingsVersion, List<String> taskIds) {

    private static final Pattern PUBLIC_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    public static boolean validId(String value) {
        return value != null && PUBLIC_ID.matcher(value).matches();
    }

    public StartInput {
        if (settingsVersion < 1 || taskIds == null || taskIds.isEmpty()
                || taskIds.stream().anyMatch(id -> !validId(id))
                || new HashSet<>(taskIds).size() != taskIds.size()) {
            throw new StartException(INVALID_INPUT);
        }
        // #40은 배열 순서까지 비교한다. DB 잠금 순서와 별개로 요청 순서를 유지한다.
        taskIds = List.copyOf(taskIds);
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static StartInput from(JsonNode body) {
        if (body == null || !body.isObject() || body.size() != 2
                || !body.path("settingsVersion").isIntegralNumber()
                || !body.path("settingsVersion").canConvertToLong() || !body.path("taskIds").isArray()) {
            throw new StartException(INVALID_INPUT);
        }
        var ids = new ArrayList<String>();
        for (var id : body.get("taskIds")) {
            if (!id.isString()) {
                throw new StartException(INVALID_INPUT);
            }
            ids.add(id.asString());
        }
        return new StartInput(body.get("settingsVersion").asLong(), ids);
    }

    @Override
    public String toString() {
        return "StartInput[count=" + taskIds.size() + "]";
    }
}
