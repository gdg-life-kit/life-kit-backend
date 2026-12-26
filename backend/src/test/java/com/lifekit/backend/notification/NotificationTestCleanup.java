package com.lifekit.backend.notification;

import com.lifekit.backend.user.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;

/** 각 테스트가 직접 생성한 회원의 알림만 참조 대상보다 먼저 정리한다. */
public final class NotificationTestCleanup {

    private NotificationTestCleanup() {}

    public static void deleteFor(JdbcTemplate jdbc, User... participants) {
        for (User user : participants) {
            // 준비 도중 실패해 일부 회원이 없는 경우에도 나머지 정리를 계속한다.
            if (user != null && user.getId() != null) {
                jdbc.update("DELETE FROM notifications WHERE user_id = ?", user.getId());
            }
        }
    }
}
