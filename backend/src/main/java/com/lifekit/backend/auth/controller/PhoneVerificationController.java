package com.lifekit.backend.auth.controller;

import com.lifekit.backend.auth.dto.*;
import com.lifekit.backend.auth.entity.VerificationPurpose;
import com.lifekit.backend.auth.service.AccountService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import com.lifekit.backend.auth.service.PhoneVerificationService;

import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class PhoneVerificationController {

    private final AccountService accounts;
    private final PhoneVerificationService service;

    public PhoneVerificationController(
            PhoneVerificationService service, AccountService accounts) {
        this.accounts = accounts;
        this.service = service;
    }

    @PostMapping("/challenges")
    public ResponseEntity<ChallengeResponse> sendCode(
            @Valid @RequestBody ChallengeRequest request, @AuthenticationPrincipal Jwt jwt) {
        if (request.purpose() == VerificationPurpose.PASSWORD_RESET
                || request.purpose() == VerificationPurpose.PHONE_CHANGE) {
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                    .body(accounts.challenge(request, jwt));
        }

        return ResponseEntity.accepted()
                .cacheControl(CacheControl.noStore())
                .body(service.sendCode(request));
    }

    @PostMapping("/verifications")
    public ResponseEntity<ProofResponse> verifyCode(
            @Valid @RequestBody VerifyRequest request) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.verifyCode(request));
    }
}
