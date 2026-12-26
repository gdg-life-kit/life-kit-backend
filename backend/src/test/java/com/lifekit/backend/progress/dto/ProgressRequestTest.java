package com.lifekit.backend.progress.dto;

import static com.lifekit.backend.progress.dto.ProgressRequest.Type.*;
import static org.assertj.core.api.Assertions.*;

import com.lifekit.backend.progress.service.ProgressException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class ProgressRequestTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void validatesUnicodeLengthWithoutTrimming() {
        assertThat(new ProgressRequest(NOTE, "가").note()).isEqualTo("가");
        String text = "🍀".repeat(500);
        assertThat(new ProgressRequest(NOTE, text).note()).isEqualTo(text);
        for (var type : ProgressRequest.Type.values()) {
            assertThatThrownBy(() -> new ProgressRequest(type, text + "가")).isInstanceOf(ProgressException.class);
        }
        var request = json.readValue("""
                {"note":"  가  나  ","type":"COMPLETE"}
                """, ProgressRequest.class);
        assertThat(request.note()).isEqualTo("  가  나  ");
        assertThat(request.toString()).doesNotContain(request.note());
        assertThat(json.readValue("{\"type\":\"COMPLETE\"}", ProgressRequest.class))
                .isEqualTo(new ProgressRequest(COMPLETE, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "[]", "{\"type\":0}", "{\"type\":\"OTHER\"}",
            "{\"type\":\"NOTE\"}", "{\"type\":\"NOTE\",\"note\":\"\"}",
            "{\"type\":\"NOTE\",\"note\":\"  \"}", "{\"type\":\"NOTE\",\"note\":123}",
            "{\"type\":\"COMPLETE\",\"note\":null}", "{\"type\":\"COMPLETE\",\"note\":\" \"}",
            "{\"type\":\"COMPLETE\",\"taskId\":1}"})
    void rejectsInvalidInput(String input) {
        assertThatThrownBy(() -> json.readValue(input, ProgressRequest.class)).isInstanceOf(JacksonException.class);
    }
}
