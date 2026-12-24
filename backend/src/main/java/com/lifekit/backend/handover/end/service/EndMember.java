package com.lifekit.backend.handover.end.service;

import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;

public final class EndMember {

    private EndMember() {}

    // #14 필터가 검증한 회원 JWT의 공개 ID만 사용한다. 헤더 원문이나 요청의 회원 ID를 직접 해석하지 않는다.
    public static long requireId(Authentication authentication, UserRepository users) {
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
