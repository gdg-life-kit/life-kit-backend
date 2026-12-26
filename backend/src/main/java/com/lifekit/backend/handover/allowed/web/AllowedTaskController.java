package com.lifekit.backend.handover.allowed.web;

import com.lifekit.backend.handover.allowed.dto.AllowedTasksResponse;
import com.lifekit.backend.handover.allowed.service.AllowedTaskService;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class AllowedTaskController {

    private final AllowedTaskService service;
    private final UserRepository users;

    @GetMapping("/api/v1/delegations/{delegationId}/tasks")
    public ResponseEntity<AllowedTasksResponse> list(Authentication authentication, @PathVariable String delegationId) {
        var response = service.list(memberId(authentication), delegationId);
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
