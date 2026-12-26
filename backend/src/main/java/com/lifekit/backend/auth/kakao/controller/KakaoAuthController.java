package com.lifekit.backend.auth.kakao.controller;

import com.lifekit.backend.auth.dto.LoginResponse;
import com.lifekit.backend.auth.kakao.dto.KakaoExchangeRequest;
import com.lifekit.backend.auth.kakao.dto.KakaoLinkRequest;
import com.lifekit.backend.auth.kakao.dto.KakaoSignupRequest;
import com.lifekit.backend.auth.kakao.dto.KakaoStartResponse;
import com.lifekit.backend.auth.kakao.service.KakaoAuthFlowService;
import com.lifekit.backend.auth.kakao.service.KakaoExchangeService;
import com.lifekit.backend.auth.kakao.service.KakaoMemberService.ExchangeResult;
import com.lifekit.backend.auth.kakao.service.KakaoRateLimiter;
import com.lifekit.backend.auth.kakao.service.KakaoSignupService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth/kakao")
public class KakaoAuthController {

    private static final String COOKIE_NAME = "lk_kakao";
    private static final String COOKIE_PATH = "/api/v1/auth/kakao";

    private final KakaoAuthFlowService flowService;
    private final KakaoExchangeService exchangeService;
    private final KakaoSignupService signupService;
    private final KakaoRateLimiter rateLimiter;

    public KakaoAuthController(
            KakaoAuthFlowService flowService,
            KakaoExchangeService exchangeService,
            KakaoSignupService signupService,
            KakaoRateLimiter rateLimiter) {

        this.flowService = flowService;
        this.exchangeService = exchangeService;
        this.signupService = signupService;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping("/start")
    public ResponseEntity<KakaoStartResponse> start(
            HttpServletRequest request) {

        rateLimiter.check("start", request.getRemoteAddr());

        KakaoAuthFlowService.StartedFlow flow = flowService.start();

        ResponseCookie cookie = createCookie(
                flow.cookieToken(), Duration.ofMinutes(5));

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(new KakaoStartResponse(flow.authorizationUrl()));
    }

    @PostMapping("/exchange")
    public ResponseEntity<?> exchange(
            @CookieValue(name = COOKIE_NAME, required = false)
            String cookieToken,
            @Valid @RequestBody KakaoExchangeRequest request,
            HttpServletRequest servletRequest) {

        rateLimiter.check("exchange", servletRequest.getRemoteAddr());

        ExchangeResult result =
                exchangeService.exchange(cookieToken, request);

        ResponseCookie cookie = createCookie("", Duration.ZERO);

        if (result.session() != null) {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.SET_COOKIE, cookie.toString())
                    .body(result.session());
        }

        return ResponseEntity.accepted()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(result.pending());
    }

    @PostMapping("/link")
    public ResponseEntity<LoginResponse> link(
            @Valid @RequestBody KakaoLinkRequest request, HttpServletRequest servletRequest) {
        rateLimiter.check("link", servletRequest.getRemoteAddr());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(signupService.link(request));
    }

    @PostMapping("/signup")
    public ResponseEntity<LoginResponse> signup(
            @Valid @RequestBody KakaoSignupRequest request,
            HttpServletRequest servletRequest) {

        rateLimiter.check("signup", servletRequest.getRemoteAddr());

        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(signupService.signup(request));
    }

    private ResponseCookie createCookie(
            String value, Duration maxAge) {

        return ResponseCookie.from(COOKIE_NAME, value)
                .httpOnly(true)
                .secure(true)
                // 교차 사이트 POST를 허용하고, 지원 브라우저에서는 프론트 사이트별로 인증 시도를 격리한다.
                .sameSite("None")
                .partitioned(true)
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build();
    }
}
