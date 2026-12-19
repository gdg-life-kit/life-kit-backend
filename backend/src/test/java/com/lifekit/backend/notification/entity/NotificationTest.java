package com.lifekit.backend.notification.entity;

import static org.assertj.core.api.Assertions.*;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class NotificationTest {

    private final LocalDateTime now = LocalDateTime.of(2026, 12, 18, 0, 0);

    @ParameterizedTest
    @EnumSource(value = NotificationType.class, names = "DELEGATION_.*", mode = EnumSource.Mode.MATCH_ALL)
    void delegationNotificationsNeedADetailTarget(NotificationType type) {
        assertThatIllegalArgumentException().isThrownBy(() ->
                new Notification("event", 1, type, "제목", "내용", null, null, null, now));
        Notification saved = new Notification("event", 1, type, "제목", "내용", 2L, null, null, now);
        assertThat(saved.getDelegationId()).isEqualTo(2L);
        assertThat(saved.isRead()).isFalse();
        assertThat(saved.getPublicId()).startsWith("nt_");
    }

    @Test
    void validatesTextByUnicodeCodePoint() {
        String title = "가".repeat(100);
        String message = "🔔".repeat(200);
        assertThat(create(title, message).getMessage()).isEqualTo(message);
        assertThatIllegalArgumentException().isThrownBy(() -> create(title + "가", message));
        assertThatIllegalArgumentException().isThrownBy(() -> create(title, message + "가"));
        assertThatIllegalArgumentException().isThrownBy(() -> create(" ", message));
        assertThatIllegalArgumentException().isThrownBy(() -> create(title, null));
    }

    @Test
    void requiresNavigationTargetForRejectionAndExpiry() {
        for (var type : java.util.List.of(NotificationType.TASK_REJECTED, NotificationType.EXPIRING_SOON)) {
            assertThatIllegalArgumentException().isThrownBy(() ->
                    new Notification("event", 1, type, "제목", "내용", null, null, null, now));
        }
    }

    private Notification create(String title, String message) {
        return new Notification("event", 1, NotificationType.EXPIRING_SOON, title, message, null, null, 1L, now);
    }
}
