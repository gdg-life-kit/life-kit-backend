package com.lifekit.backend.auth.controller;

import com.lifekit.backend.auth.dto.*;
import com.lifekit.backend.auth.service.PhoneVerificationService;

import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class PhoneVerificationController {

    private final PhoneVerificationService service;

    public PhoneVerificationController(
            PhoneVerificationService service) {
        this.service = service;
    }

    @PostMapping("/challenges")
    public ResponseEntity<ChallengeResponse> sendCode(
            @Valid @RequestBody ChallengeRequest request) {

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
