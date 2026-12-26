package com.lifekit.backend.decision.dto;

import static org.assertj.core.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class DecisionRequestTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void parsesOnlyNamedDecisions() {
        for (Decision decision : Decision.values()) {
            var input = json.createObjectNode().put("decision", decision.name());
            assertThat(json.treeToValue(input, DecisionRequest.class).decision()).isEqualTo(decision);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "[]", "{\"decision\":null}", "{\"decision\":0}", "{\"decision\":\"accept\"}",
            "{\"decision\":\"REJECT\",\"reason\":null}", "{\"decision\":\"ACCEPT\",\"taskId\":1}"})
    void rejectsUnknownFieldsAndInvalidDecision(String input) {
        assertThatThrownBy(() -> json.readValue(input, DecisionRequest.class))
                .isInstanceOf(tools.jackson.core.JacksonException.class);
    }
}
