package com.lifekit.backend.auth.controller;

import com.lifekit.backend.auth.dto.ProfileResponse;
import com.lifekit.backend.auth.service.MemberProfileService;
import com.lifekit.backend.auth.service.MemberSessionService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class MemberSessionController {

    private final MemberSessionService sessionService;
    private final MemberProfileService profileService;

    public MemberSessionController(
            MemberSessionService sessionService,
            MemberProfileService profileService) {

        this.sessionService = sessionService;
        this.profileService = profileService;
    }

    @DeleteMapping("/auth/session")
    public ResponseEntity<Void> logout(
            @AuthenticationPrincipal Jwt jwt) {

        sessionService.revoke(jwt);

        return ResponseEntity.noContent()
                .cacheControl(CacheControl.noStore())
                .build();
    }

    @GetMapping("/me")
    public ResponseEntity<ProfileResponse> me(
            @AuthenticationPrincipal Jwt jwt) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(profileService.getProfile(jwt.getSubject()));
    }
}
