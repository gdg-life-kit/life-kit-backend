package com.lifekit.backend.global.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration(proxyBeanMethods = false)
public class CorsConfig {

    private static final String FRONTEND = "https://life-kit-front.vercel.app";

    private static final String LOCAL_FRONTEND = "http://localhost:5173";

    @Bean
    public UrlBasedCorsConfigurationSource corsConfigurationSource(Environment environment) {
        // dev에서는 명시한 프론트 출처만 예외로 허용한다. 혼합 프로필에는 예외를 적용하지 않는다.
        String[] profiles = environment.getActiveProfiles();
        boolean local = profiles.length == 1 && "local".equals(profiles[0]);
        boolean dev = profiles.length == 1 && "dev".equals(profiles[0]);
        String defaults = local ? FRONTEND + "," + LOCAL_FRONTEND : FRONTEND;
        String origins = environment.getProperty("CORS_ALLOWED_ORIGINS", defaults);
        long maxAge = environment.getProperty("CORS_MAX_AGE", Long.class, 3600L);
        if (maxAge < 0) {
            throw new IllegalArgumentException("CORS_MAX_AGE는 0 이상의 초 단위 값이어야 합니다.");
        }

        var api = new CorsConfiguration();
        api.setAllowedOrigins(Arrays.stream(origins.split(",", -1))
                .map(String::strip)
                .map(origin -> validateOrigin(origin, local, dev))
                .distinct().toList());
        // OPTIONS 사전 요청은 CorsFilter가 요청 대상 메서드를 기준으로 처리한다.
        api.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE"));
        api.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", "Accept"));
        api.setMaxAge(maxAge);

        // AUTH-08·09만 임시 쿠키를 사용한다. 먼저 일치하는 설정이 적용되므로 구체 경로부터 등록한다.
        var kakao = new CorsConfiguration(api);
        kakao.setAllowedMethods(List.of("POST"));
        kakao.setAllowCredentials(true);

        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/auth/kakao/start", kakao);
        source.registerCorsConfiguration("/api/v1/auth/kakao/exchange", kakao);
        var challenges = new CorsConfiguration(api);
        challenges.setExposedHeaders(List.of("Retry-After"));
        source.registerCorsConfiguration("/api/v1/auth/challenges", challenges);
        source.registerCorsConfiguration("/api/v1/**", api);
        return source;
    }

    private static String validateOrigin(String origin, boolean local, boolean dev) {
        if (dev && LOCAL_FRONTEND.equals(origin)) {
            return origin;
        }
        try {
            URI uri = new URI(origin);
            String host = uri.getHost();
            boolean loopback = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host)
                    || "[::1]".equals(host);
            boolean secure = "https".equalsIgnoreCase(uri.getScheme());
            boolean localHttp = local && loopback && "http".equalsIgnoreCase(uri.getScheme());
            if (host != null && (secure || localHttp) && (local || !loopback)
                    && uri.getRawUserInfo() == null && uri.getRawPath().isEmpty()
                    && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && !uri.getRawAuthority().endsWith(":") && uri.getPort() != 0 && uri.getPort() <= 65535) {
                return origin;
            }
        } catch (URISyntaxException ignored) {
            // 잘못된 설정에 포함될 수 있는 사용자 정보나 쿼리를 예외에 남기지 않는다.
        }
        throw new IllegalArgumentException("CORS_ALLOWED_ORIGINS에 유효한 출처만 지정해 주세요.");
    }
}
