package com.lifekit.backend.global.config;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@org.springframework.context.annotation.Import(CorsConfig.class)
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http)
            throws Exception {

        return http
                .cors(org.springframework.security.config.Customizer.withDefaults())
                .csrf(csrf -> csrf.ignoringRequestMatchers(
                        "/api/v1/auth/challenges",
                        "/api/v1/auth/verifications",
                        "/api/v1/auth/signup",
                        "/api/v1/auth/login",
                        "/api/v1/auth/password-reset",
                        "/api/v1/auth/delegate-sessions",
                        "/api/v1/auth/kakao/start",
                        "/api/v1/auth/kakao/exchange",
                        "/api/v1/auth/kakao/link",
                        "/api/v1/auth/kakao/signup",
                        "/api/v1/auth/session",
                        "/api/v1/me", "/api/v1/me/password", "/api/v1/me/phone",
                        "/api/v1/me/life-entries",
                        "/api/v1/me/life-entries/*",
                        "/api/v1/delegations",
                        "/api/v1/delegations/*",
                        "/api/v1/delegations/*/decision", "/api/v1/delegations/*/verify",
                        "/api/v1/me/tasks",
                        "/api/v1/me/tasks/*",
                        "/api/v1/me/tasks/*/delegate-permission"))

                .sessionManagement(session -> session.sessionCreationPolicy(
                        SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/health").permitAll()
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/auth/challenges",
                                "/api/v1/auth/verifications",
                                "/api/v1/auth/signup",
                                "/api/v1/auth/login",
                                "/api/v1/auth/password-reset",
                                "/api/v1/auth/delegate-sessions",
                                "/api/v1/auth/kakao/start",
                                "/api/v1/auth/kakao/exchange",
                                "/api/v1/auth/kakao/link",
                                "/api/v1/auth/kakao/signup")
                        .permitAll()
                        .requestMatchers(
                                HttpMethod.GET, "/api/v1/me")
                        .authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/me", "/api/v1/me/password", "/api/v1/me/phone")
                        .authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/me")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.DELETE, "/api/v1/auth/session")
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
                        .requestMatchers(
                                HttpMethod.GET, "/api/v1/delegations")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.POST, "/api/v1/delegations")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.POST, "/api/v1/delegations/*/decision", "/api/v1/delegations/*/verify")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.DELETE, "/api/v1/delegations/*")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.GET, "/api/v1/delegations/*")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.GET, "/api/v1/me/tasks")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.POST, "/api/v1/me/tasks")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.PUT, "/api/v1/me/tasks/*",
                                "/api/v1/me/tasks/*/delegate-permission")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.DELETE, "/api/v1/me/tasks/*")
                        .authenticated()
                        .requestMatchers(
                                HttpMethod.GET, "/api/v1/me/home")
                        .authenticated()
                        .anyRequest()
                        .denyAll())
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint((request, response, error) ->
                                writeUnauthorized(response))
                        .accessDeniedHandler((request, response, error) ->
                                writeForbidden(response)))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(Customizer.withDefaults())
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
