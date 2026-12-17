package com.lifekit.backend.auth.controller;

import com.lifekit.backend.auth.dto.DelegateAuthRequest;
import com.lifekit.backend.auth.dto.LoginResponse;
import com.lifekit.backend.auth.service.DelegateAuthRateLimiter;
import com.lifekit.backend.auth.service.DelegateAuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class DelegateAuthController {

    private final DelegateAuthService delegateAuthService;
    private final DelegateAuthRateLimiter rateLimiter;

    public DelegateAuthController(
            DelegateAuthService delegateAuthService,
            DelegateAuthRateLimiter rateLimiter) {

        this.delegateAuthService = delegateAuthService;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping("/delegate-sessions")
    public ResponseEntity<LoginResponse> authenticate(
            @Valid @RequestBody DelegateAuthRequest request,
            HttpServletRequest servletRequest) {

        rateLimiter.checkIp(servletRequest.getRemoteAddr());

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(delegateAuthService.authenticate(request));
    }
}
