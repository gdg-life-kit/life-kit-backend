package com.lifekit.backend.handover.list.web;

import com.lifekit.backend.handover.list.dto.HandoverListResponse;
import com.lifekit.backend.handover.list.service.HandoverListService;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/handovers")
@RequiredArgsConstructor
public class HandoverListController {

    private final HandoverListService service;
    private final UserRepository users;

    @GetMapping
    public ResponseEntity<HandoverListResponse> list(Authentication authentication) {
        var response = service.list(memberId(authentication));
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
