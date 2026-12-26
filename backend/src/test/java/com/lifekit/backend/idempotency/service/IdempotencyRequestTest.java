package com.lifekit.backend.idempotency.service;

import static org.assertj.core.api.Assertions.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class IdempotencyRequestTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final String key = UUID.randomUUID().toString();

    @Test
    void requiresFullUuidAndValidResource() {
        for (String invalid : new String[]{null, "", "1-1-1-1-1", "not-a-uuid", key + " "}) {
            assertThatThrownBy(() -> IdempotencyRequest.end(1, "ho_a", invalid))
                    .isInstanceOf(IdempotencyException.class).hasMessage("INVALID_INPUT");
        }
        assertThatThrownBy(() -> IdempotencyRequest.end(1, "ho_a/end", key))
                .isInstanceOf(IdempotencyException.class);
        assertThat(IdempotencyRequest.end(1, "ho_a", key.toUpperCase()).key).isEqualTo(key);
    }

    @Test
    void ignoresJsonFormattingButPreservesArrayOrder() {
        var first = json.readTree("""
                {"settingsVersion":1,"taskIds":["t1","t2"]}
                """);
        var reordered = json.readTree("""
                { "taskIds": ["t1", "t2"], "settingsVersion": 1 }
                """);
        var reversed = json.readTree("""
                {"settingsVersion":1,"taskIds":["t2","t1"]}
                """);
        byte[] hash = IdempotencyRequest.start(1, "dl_a", key, first).hash();
        assertThat(hash).hasSize(32).isEqualTo(IdempotencyRequest.start(1, "dl_a", key, reordered).hash());
        assertThat(hash).isNotEqualTo(IdempotencyRequest.start(1, "dl_a", key, reversed).hash());
    }

    @Test
    void preservesWhitespaceInsideNotes() {
        var first = json.createObjectNode().put("type", "NOTE").put("note", "a b");
        var second = json.createObjectNode().put("type", "NOTE").put("note", "ab");
        assertThat(IdempotencyRequest.progress(2, key, first).hash())
                .isNotEqualTo(IdempotencyRequest.progress(2, key, second).hash());
    }
}
