package com.lifekit.backend.global.config;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.withDefaults;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@Import(CorsConfig.class)
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http, UrlBasedCorsConfigurationSource corsConfigurationSource) throws Exception {

        // 쿠키로 인증하지 않는 변경 요청만 HTTP 메서드와 경로를 함께 지정한다.
        var kakaoStart = withDefaults().matcher(HttpMethod.POST, "/api/v1/auth/kakao/start");
        var kakaoExchange = withDefaults().matcher(HttpMethod.POST, "/api/v1/auth/kakao/exchange");
        var kakaoSignup = withDefaults().matcher(HttpMethod.POST, "/api/v1/auth/kakao/signup");
        var kakaoLink = withDefaults().matcher(HttpMethod.POST, "/api/v1/auth/kakao/link");
        var reset = withDefaults().matcher(HttpMethod.POST, "/api/v1/auth/password-reset");
        var name = withDefaults().matcher(HttpMethod.PUT, "/api/v1/me");
        var phone = withDefaults().matcher(HttpMethod.PUT, "/api/v1/me/phone");
        var password = withDefaults().matcher(HttpMethod.PUT, "/api/v1/me/password");
        var withdraw = withDefaults().matcher(HttpMethod.DELETE, "/api/v1/me");

        return http
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .csrf(csrf -> csrf.ignoringRequestMatchers(
                        "/api/v1/auth/challenges",
                        "/api/v1/auth/verifications",
                        "/api/v1/auth/signup",
                        "/api/v1/auth/login",
                        "/api/v1/auth/delegate-sessions",
                        "/api/v1/me/life-entries",
                        "/api/v1/me/life-entries/*",
                        "/api/v1/auth/session")
                        .ignoringRequestMatchers(kakaoStart, kakaoExchange, kakaoSignup, kakaoLink)
                        .ignoringRequestMatchers(reset, name, phone, password, withdraw))
                .csrf(csrf -> csrf.ignoringRequestMatchers(
                        withDefaults().matcher(HttpMethod.POST, "/api/v1/delegations"),
                        withDefaults().matcher(HttpMethod.POST, "/api/v1/delegations/*/decision"),
                        withDefaults().matcher(HttpMethod.POST, "/api/v1/delegations/*/verify"),
                        withDefaults().matcher(HttpMethod.DELETE, "/api/v1/delegations/*")))
                .csrf(csrf -> csrf.ignoringRequestMatchers(
                        withDefaults().matcher(HttpMethod.POST, "/api/v1/me/tasks"),
                        withDefaults().matcher(HttpMethod.PUT, "/api/v1/me/tasks/*"),
                        withDefaults().matcher(HttpMethod.DELETE, "/api/v1/me/tasks/*")))
                .sessionManagement(session -> session.sessionCreationPolicy(
                        SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(kakaoStart, kakaoExchange, kakaoSignup, kakaoLink).permitAll()
                        .requestMatchers(HttpMethod.GET, "/health").permitAll()
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/auth/challenges",
                                "/api/v1/auth/verifications",
                                "/api/v1/auth/signup",
                                "/api/v1/auth/login",
                                "/api/v1/auth/delegate-sessions")
                        .permitAll()
                        // 비로그인 비밀번호 재설정의 본인 인증 증표는 회원 서비스에서 검증한다.
                        .requestMatchers(reset).permitAll()
                        .requestMatchers(name, phone, password, withdraw).authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/me")
                        .authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/auth/session")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.GET, "/api/v1/me/life-entries")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.POST, "/api/v1/me/life-entries")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.PUT, "/api/v1/me/life-entries/*")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.DELETE, "/api/v1/me/life-entries/*")
                        .authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/delegations").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/delegations/*").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/delegations").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/delegations/*/decision").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/delegations/*/verify").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/delegations/*").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/me/tasks").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/me/tasks").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/me/tasks/*").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/me/tasks/*").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/v1/me/home").authenticated()
                        .anyRequest()
                        .denyAll())
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint((request, response, error) ->
                                writeUnauthorized(response))
                        .accessDeniedHandler((request, response, error) ->
                                writeForbidden(response)))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(Customizer.withDefaults())
                        .authenticationConverter(MemberBearerConverter.create())
                        .authenticationEntryPoint((request, response, error) ->
                                writeUnauthorized(response))
                        .accessDeniedHandler((request, response, error) ->
                                writeForbidden(response)))
                .build();
    }

    private void writeUnauthorized(HttpServletResponse response)
            throws IOException {

        response.setHeader("WWW-Authenticate", "Bearer");

        writeError(
                response,
                401,
                "AUTH_REQUIRED",
                "로그인 정보가 유효하지 않습니다.");
    }

    private void writeForbidden(HttpServletResponse response)
            throws IOException {

        writeError(
                response,
                403,
                "FORBIDDEN",
                "허용되지 않은 작업입니다.");
    }

    private void writeError(
            HttpServletResponse response,
            int status,
            String code,
            String message) throws IOException {

        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Cache-Control", "no-store");

        response.getWriter().write(
                """
                {
                  "code": "%s",
                  "message": "%s",
                  "traceId": "tr_%s"
                }
                """.formatted(code, message, UUID.randomUUID()));
    }
}
