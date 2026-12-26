package com.lifekit.backend.home.controller;

import com.lifekit.backend.home.dto.HomeResponse;
import com.lifekit.backend.home.service.HomeService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/me/home")
public class HomeController {

    private final HomeService homeService;

    public HomeController(HomeService homeService) {
        this.homeService = homeService;
    }

    @GetMapping
    public ResponseEntity<HomeResponse> getHome(
            @AuthenticationPrincipal Jwt jwt) {

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(homeService.getHome(jwt.getSubject()));
    }
}
