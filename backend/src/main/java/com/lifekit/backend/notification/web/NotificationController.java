package com.lifekit.backend.notification.web;

import com.lifekit.backend.notification.dto.NotificationSettings;
import com.lifekit.backend.notification.dto.Notifications;
import com.lifekit.backend.notification.service.NotificationService;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1/me/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private static final Pattern PUBLIC_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private final NotificationService notifications;
    private final UserRepository users;

    @GetMapping("/settings")
    public ResponseEntity<NotificationSettings> settings(Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(notifications.settings(memberId(authentication)));
    }

    @PutMapping("/settings")
    public ResponseEntity<NotificationSettings> replaceSettings(Authentication authentication,
                                                                 @RequestBody JsonNode input) {
        long userId = memberId(authentication);
        // 부분 입력이나 문자열을 false로 변환해 알림이 의도치 않게 꺼지는 일을 막는다.
        if (!input.isObject() || input.size() != 2 || !input.path("handoverEnabled").isBoolean()
                || !input.path("expiryEnabled").isBoolean()) {
            throw new InvalidSettings();
        }
        var settings = new NotificationSettings(input.get("handoverEnabled").asBoolean(),
                input.get("expiryEnabled").asBoolean());
        notifications.saveSettings(userId, settings);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings);
    }

    static final class InvalidSettings extends RuntimeException {}

    @GetMapping
    public ResponseEntity<Notifications> inbox(Authentication authentication) {
        var inbox = notifications.inbox(memberId(authentication));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(inbox);
    }

    @PutMapping("/{notificationId}/read")
    public ResponseEntity<Void> read(Authentication authentication, @PathVariable String notificationId) {
        long userId = memberId(authentication);
        if (!PUBLIC_ID.matcher(notificationId).matches()) {
            throw new InvalidNotificationId();
        }
        // 읽음 처리로 연결 요청에 응답하거나 업무 상태를 변경하지 않는다.
        notifications.markRead(userId, notificationId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    // #14 필터가 검증한 회원 JWT의 공개 ID만 사용한다. 헤더 원문이나 요청의 회원 ID를 직접 해석하지 않는다.
    private long memberId(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof Jwt jwt)
                || jwt.getAudience() == null || !jwt.getAudience().contains("life-kit-member")
                || jwt.getSubject() == null || jwt.getSubject().isBlank() || jwt.getSubject().length() > 64) {
            throw new BadCredentialsException("AUTH_REQUIRED");
        }
        return users.findByPublicId(jwt.getSubject())
                .filter(user -> jwt.getSubject().equals(user.getPublicId()) && user.getStatus() == UserStatus.ACTIVE)
                .orElseThrow(() -> new BadCredentialsException("AUTH_REQUIRED")).getId();
    }

    static final class InvalidNotificationId extends RuntimeException {}
}
