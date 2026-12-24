package com.lifekit.backend.auth.controller;

import com.lifekit.backend.auth.dto.LoginRequest;
import com.lifekit.backend.auth.dto.LoginResponse;
import com.lifekit.backend.auth.service.LoginRateLimiter;
import com.lifekit.backend.auth.service.LoginService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class LoginController {

    private final LoginService loginService;
    private final LoginRateLimiter loginRateLimiter;

    public LoginController(
            LoginService loginService,
            LoginRateLimiter loginRateLimiter) {

        this.loginService = loginService;
        this.loginRateLimiter = loginRateLimiter;
    }

    @PostMapping("/login")
    public ResponseEntity<LoginResponse> login(
            @Valid @RequestBody LoginRequest request) {

        loginRateLimiter.check(request.phone());

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(loginService.login(request));
    }
}
