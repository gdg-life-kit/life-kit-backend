package com.lifekit.backend.tasklink.entity;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class TaskAccessTokenTest {

    private final LocalDateTime now = LocalDateTime.of(2026, 12, 18, 0, 0);

    @Test
    void requiresPersistedTaskAndSha256Digest() {
        assertThatIllegalArgumentException().isThrownBy(() ->
                new TaskAccessToken(0, "a".repeat(64), now.plusDays(1), now));
        assertThatIllegalArgumentException().isThrownBy(() ->
                new TaskAccessToken(1, "invalid", now.plusDays(1), now));
    }

    @Test
    void rejectsEmptyValidityPeriod() {
        assertThatIllegalArgumentException().isThrownBy(() ->
                new TaskAccessToken(1, "a".repeat(64), now, now));
    }
}
