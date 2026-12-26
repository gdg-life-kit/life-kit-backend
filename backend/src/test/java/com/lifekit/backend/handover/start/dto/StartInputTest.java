package com.lifekit.backend.handover.start.dto;

import static org.assertj.core.api.Assertions.*;

import com.lifekit.backend.handover.start.service.StartException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class StartInputTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void acceptsOnlyPublicIdsAndPreservesSelectionOrder() {
        var input = json.readValue("""
                {"taskIds":["tk_2","tk-1"],"settingsVersion":3}
                """, StartInput.class);
        var ids = new ArrayList<>(List.of("tk_2", "tk-1"));
        var copy = new StartInput(3, ids);
        ids.clear();
        assertThat(input).isEqualTo(copy);
        assertThat(input.taskIds()).containsExactly("tk_2", "tk-1");
        assertThat(StartInput.validId("x".repeat(64))).isTrue();
        assertThat(StartInput.validId("x".repeat(65))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "null", "[]",
            "{\"taskIds\":[\"tk\"]}",
            "{\"settingsVersion\":1}",
            "{\"settingsVersion\":0,\"taskIds\":[\"tk\"]}",
            "{\"settingsVersion\":1.0,\"taskIds\":[\"tk\"]}",
            "{\"settingsVersion\":\"1\",\"taskIds\":[\"tk\"]}",
            "{\"settingsVersion\":9223372036854775808,\"taskIds\":[\"tk\"]}",
            "{\"settingsVersion\":1,\"taskIds\":null}",
            "{\"settingsVersion\":1,\"taskIds\":[]}",
            "{\"settingsVersion\":1,\"taskIds\":[null]}",
            "{\"settingsVersion\":1,\"taskIds\":[1]}",
            "{\"settingsVersion\":1,\"taskIds\":[\"\"]}",
            "{\"settingsVersion\":1,\"taskIds\":[\"a/b\"]}",
            "{\"settingsVersion\":1,\"taskIds\":[\"tk\",\"tk\"]}",
            "{\"settingsVersion\":1,\"taskIds\":[\"tk\"],\"ownerId\":1}"
    })
    void rejectsInvalidBodyWithoutCoercion(String body) {
        assertThatThrownBy(() -> StartInput.from(json.readTree(body)))
                .isInstanceOf(StartException.class).hasMessage("INVALID_INPUT");
    }
}
