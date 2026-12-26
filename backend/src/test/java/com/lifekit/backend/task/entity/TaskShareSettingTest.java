
package com.lifekit.backend.task.entity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class TaskShareSettingTest {

    @Test
    void sameShareUntilKeepsExpiryNotifiedAt() {
        LocalDateTime shareUntil = LocalDateTime.of(2026, 12, 31, 0, 0);
        LocalDateTime notifiedAt = LocalDateTime.of(2026, 12, 30, 10, 0);

        TaskShareSetting setting = new TaskShareSetting(null, shareUntil);
        ReflectionTestUtils.setField(setting, "expiryNotifiedAt", notifiedAt);

        setting.updateShareUntil(shareUntil);

        assertThat(setting.getExpiryNotifiedAt()).isEqualTo(notifiedAt);
    }

    @Test
    void changedShareUntilClearsExpiryNotifiedAt() {
        TaskShareSetting setting = new TaskShareSetting(
                null, LocalDateTime.of(2026, 12, 31, 0, 0));

        ReflectionTestUtils.setField(
                setting,
                "expiryNotifiedAt",
                LocalDateTime.of(2026, 12, 30, 10, 0));

        setting.updateShareUntil(LocalDateTime.of(2027, 1, 31, 0, 0));

        assertThat(setting.getExpiryNotifiedAt()).isNull();
    }

    @Test
    void clearShareUntilClearsExpiryNotifiedAt() {
        TaskShareSetting setting = new TaskShareSetting(
                null, LocalDateTime.of(2026, 12, 31, 0, 0));

        ReflectionTestUtils.setField(
                setting,
                "expiryNotifiedAt",
                LocalDateTime.of(2026, 12, 30, 10, 0));

        setting.clearShareUntil();

        assertThat(setting.getShareUntil()).isNull();
        assertThat(setting.getExpiryNotifiedAt()).isNull();
    }
}
