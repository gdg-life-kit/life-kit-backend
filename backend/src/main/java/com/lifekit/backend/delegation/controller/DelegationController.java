package com.lifekit.backend.delegation.controller;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.lifekit.backend.delegation.dto.DelegationDecisionRequest;
import com.lifekit.backend.delegation.dto.DelegationInviteRequest;
import com.lifekit.backend.delegation.dto.DelegationListResponse;
import com.lifekit.backend.delegation.dto.DelegationResponse;
import com.lifekit.backend.delegation.service.DelegationService;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/delegations")
public class DelegationController {

    private final DelegationService delegationService;

    public DelegationController(DelegationService delegationService) {
        this.delegationService = delegationService;
    }

    @PostMapping
    public ResponseEntity<DelegationResponse> invite(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody DelegationInviteRequest request) {

        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(delegationService.invite(jwt.getSubject(), request));
    }

    @GetMapping
    public ResponseEntity<DelegationListResponse> getDelegations(
            @AuthenticationPrincipal Jwt jwt) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(delegationService.getDelegations(jwt.getSubject()));
    }

    @GetMapping("/{delegationId}")
    public ResponseEntity<DelegationResponse> getDelegation(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String delegationId) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(delegationService.getDelegation(
                        jwt.getSubject(), delegationId));
    }

    @PostMapping("/{delegationId}/decision")
    public ResponseEntity<DelegationResponse> answer(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String delegationId,
            @Valid @RequestBody DelegationDecisionRequest request) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(delegationService.answer(
                        jwt.getSubject(), delegationId, request));
    }

    public record Confirmation(String proofToken) {
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static Confirmation fromJson(Map<String, Object> body) {
            if (!body.keySet().equals(Set.of("proofToken"))
                    || !(body.get("proofToken") instanceof String token)
                    || token.isBlank() || token.length() > 512) {
                throw new IllegalArgumentException("Invalid confirmation");
            }
            return new Confirmation(token);
        }
    }

    @PostMapping("/{delegationId}/verify")
    public ResponseEntity<DelegationResponse> confirm(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String delegationId,
            @RequestBody Confirmation request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(delegationService.confirm(jwt.getSubject(), delegationId, request.proofToken()));
    }

    @DeleteMapping("/{delegationId}")
    public ResponseEntity<Void> revoke(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String delegationId) {

        delegationService.revoke(jwt.getSubject(), delegationId);

        return ResponseEntity.noContent()
                .cacheControl(CacheControl.noStore())
                .build();
    }
}
