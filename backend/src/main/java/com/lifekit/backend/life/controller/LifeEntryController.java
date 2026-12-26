package com.lifekit.backend.life.controller;

import com.lifekit.backend.life.dto.LifeEntryListResponse;
import com.lifekit.backend.life.dto.LifeEntryRequest;
import com.lifekit.backend.life.dto.LifeEntryResponse;
import com.lifekit.backend.life.service.LifeEntryService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/me/life-entries")
public class LifeEntryController {

    private final LifeEntryService lifeEntryService;

    public LifeEntryController(LifeEntryService lifeEntryService) {
        this.lifeEntryService = lifeEntryService;
    }

    @GetMapping
    public ResponseEntity<LifeEntryListResponse> getEntries(
            @AuthenticationPrincipal Jwt jwt) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(lifeEntryService.getEntries(jwt.getSubject()));
    }

    @PostMapping
    public ResponseEntity<LifeEntryResponse> create(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody LifeEntryRequest request) {

        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(lifeEntryService.create(jwt.getSubject(), request));
    }

    @PutMapping("/{entryId}")
    public ResponseEntity<LifeEntryResponse> update(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String entryId,
            @Valid @RequestBody LifeEntryRequest request) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(lifeEntryService.update(
                        jwt.getSubject(), entryId, request));
    }

    @DeleteMapping("/{entryId}")
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String entryId) {

        lifeEntryService.delete(jwt.getSubject(), entryId);

        return ResponseEntity.noContent()
                .cacheControl(CacheControl.noStore())
                .build();
    }
}
