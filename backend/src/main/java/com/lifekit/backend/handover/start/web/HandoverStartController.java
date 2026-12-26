package com.lifekit.backend.handover.start.web;

import com.lifekit.backend.handover.start.dto.StartInput;
import com.lifekit.backend.handover.start.dto.Started;
import com.lifekit.backend.handover.start.service.HandoverStartService;
import com.lifekit.backend.handover.start.service.StartException;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class HandoverStartController {

    private final HandoverStartService service;
    private final UserRepository users;

    @PostMapping("/api/v1/delegations/{delegationId}/handovers")
    public ResponseEntity<Started> start(Authentication authentication, @PathVariable String delegationId,
                                         @RequestBody StartInput input, HttpServletRequest request) {
        long actor = memberId(authentication);
        // 중복 헤더에서 임의로 키를 고르지 않는다. UUID 형식과 재시도 여부는 서비스에서 검증한다.
        var keys = request.getHeaders("Idempotency-Key");
        String key = keys.hasMoreElements() ? keys.nextElement() : null;
        if (keys.hasMoreElements()) {
            throw new StartException(StartException.Code.INVALID_INPUT);
        }
        var result = service.start(actor, delegationId, key, input);
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(result);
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
