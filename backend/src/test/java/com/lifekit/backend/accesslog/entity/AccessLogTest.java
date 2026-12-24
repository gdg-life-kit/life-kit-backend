package com.lifekit.backend.accesslog.entity;

import static org.assertj.core.api.Assertions.*;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class AccessLogTest {

    @Test
    void rejectsInvalidInternalIds() {
        var now = LocalDateTime.of(2026, 12, 19, 0, 0);
        assertThatIllegalArgumentException().isThrownBy(() -> new AccessLog(0, 1, true, now));
        assertThatIllegalArgumentException().isThrownBy(() -> new AccessLog(1, -1, true, now));
        assertThatNullPointerException().isThrownBy(() -> new AccessLog(1, 2, false, null));
    }
}
