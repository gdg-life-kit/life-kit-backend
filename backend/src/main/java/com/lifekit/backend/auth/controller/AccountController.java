package com.lifekit.backend.auth.controller;

import com.lifekit.backend.auth.service.AccountService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class AccountController {
    private final AccountService accounts;

    record Reset(@NotBlank @Size(max = 512) String proofToken,
                 @NotBlank @Size(min = 10, max = 128) String newPassword) {
        @Override public String toString() { return "Reset[redacted]"; }
    }

    record Rename(@NotBlank @Size(max = 128) String currentPassword,
                  @NotBlank @Size(max = 30) String name) {
        @Override public String toString() { return "Rename[redacted]"; }
    }

    record Password(@NotBlank @Size(max = 128) String currentPassword,
                    @NotBlank @Size(min = 10, max = 128) String newPassword) {
        @Override public String toString() { return "Password[redacted]"; }
    }

    record Phone(@NotBlank @Size(max = 128) String currentPassword,
                 @NotBlank @Size(max = 512) String proofToken) {
        @Override public String toString() { return "Phone[redacted]"; }
    }

    record Withdrawal(@NotBlank @Size(max = 128) String currentPassword) {
        @Override public String toString() { return "Withdrawal[redacted]"; }
    }

    @PostMapping("/auth/password-reset")
    public ResponseEntity<Void> reset(@Valid @RequestBody Reset request) {
        accounts.reset(request.proofToken(), request.newPassword());
        return done();
    }

    @PutMapping("/me")
    public ResponseEntity<Void> rename(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Rename request) {
        accounts.rename(jwt, request.currentPassword(), request.name().strip());
        return done();
    }

    @PutMapping("/me/password")
    public ResponseEntity<Void> password(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Password request) {
        accounts.changePassword(jwt, request.currentPassword(), request.newPassword());
        return done();
    }

    @PutMapping("/me/phone")
    public ResponseEntity<Void> phone(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Phone request) {
        accounts.changePhone(jwt, request.currentPassword(), request.proofToken());
        return done();
    }

    @DeleteMapping("/me")
    public ResponseEntity<Void> withdraw(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Withdrawal request) {
        accounts.withdraw(jwt, request.currentPassword());
        return done();
    }

    private ResponseEntity<Void> done() {
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
