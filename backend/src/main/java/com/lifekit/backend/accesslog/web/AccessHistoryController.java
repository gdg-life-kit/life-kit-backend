package com.lifekit.backend.accesslog.web;

import com.lifekit.backend.accesslog.dto.AccessHistory;
import com.lifekit.backend.accesslog.service.AccessLogService;
import com.lifekit.backend.handover.end.service.EndMember;
import com.lifekit.backend.user.repository.UserRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequiredArgsConstructor
public class AccessHistoryController {
    private final AccessLogService service;
    private final UserRepository users;

    @GetMapping("/api/v1/me/access-logs")
    public ResponseEntity<AccessHistory> history(Authentication authentication,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        long ownerId = EndMember.requireId(authentication, users);
        if (page < 0 || size < 1 || size > 50) {
            throw new InvalidPage();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.ownerHistory(ownerId, page, size));
    }

    private static final class InvalidPage extends RuntimeException {}

    private record ApiError(String code, String message, String traceId) {}

    @ExceptionHandler({InvalidPage.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ApiError> invalidPage() {
        return error(400, "INVALID_INPUT", "page는 0 이상, size는 1~50 사이의 정수여야 합니다.");
    }

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ApiError> unauthorized() {
        return error(401, "AUTH_REQUIRED", "로그인 정보가 유효하지 않습니다.");
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> internal() {
        return error(500, "INTERNAL_ERROR", "열람 기록을 조회하지 못했습니다.");
    }

    private ResponseEntity<ApiError> error(int status, String code, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new ApiError(code, message, UUID.randomUUID().toString()));
    }
}
