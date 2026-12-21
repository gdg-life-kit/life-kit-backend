package com.lifekit.backend.handover.end.web;

import com.lifekit.backend.handover.end.dto.HandoverEndResponse;
import com.lifekit.backend.handover.end.service.HandoverEndException;
import com.lifekit.backend.handover.end.service.HandoverEndService;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class HandoverEndController {

    private final HandoverEndService service;
    private final UserRepository users;

    @PostMapping("/api/v1/handovers/{handoverId}/end")
    public ResponseEntity<HandoverEndResponse> end(Authentication authentication, @PathVariable String handoverId,
                                                    HttpServletRequest request) throws IOException {
        long actor = memberId(authentication);
        // 본문 없는 종료 요청만 지원한다. 중복 헤더에서 임의로 키를 선택하지 않는다.
        var keys = request.getHeaders("Idempotency-Key");
        String key = keys.hasMoreElements() ? keys.nextElement() : null;
        if (keys.hasMoreElements() || request.getContentLengthLong() > 0 || request.getInputStream().read() != -1) {
            throw new HandoverEndException(HandoverEndException.Code.INVALID_INPUT);
        }
        var response = service.end(actor, handoverId, key);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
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
}
