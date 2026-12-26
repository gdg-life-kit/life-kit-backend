package com.lifekit.backend.auth.controller;

import com.lifekit.backend.auth.dto.*;
import com.lifekit.backend.auth.entity.VerificationPurpose;
import com.lifekit.backend.auth.service.AccountService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import com.lifekit.backend.auth.service.PhoneVerificationService;

import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.delegation.service.DelegationService;
import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class PhoneVerificationController {

    private final DelegationService delegations;
    private final AccountService accounts;
    private final PhoneVerificationService service;

    public PhoneVerificationController(
            PhoneVerificationService service, AccountService accounts,
            DelegationService delegations) {
        this.delegations = delegations;
        this.accounts = accounts;
        this.service = service;
    }

    @PostMapping("/challenges")
    public ResponseEntity<ChallengeResponse> sendCode(
            @Valid @RequestBody ChallengeRequest request, @AuthenticationPrincipal Jwt jwt) {
        if (request.purpose() == VerificationPurpose.DELEGATION_CONFIRM) {
            if (jwt == null) throw new AuthException(
                    401, "AUTH_REQUIRED", "로그인이 필요합니다.");
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                    .body(delegations.challenge(jwt.getSubject(), request));
        }
        if (request.purpose() == VerificationPurpose.KAKAO_LINK
                || request.purpose() == VerificationPurpose.PASSWORD_RESET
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
