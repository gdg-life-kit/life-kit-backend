package com.lifekit.backend.global.config;

import static org.springframework.http.HttpMethod.*;
import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.withDefaults;

import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationConverter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public class HandoverSecurityConfig {

    private static final RequestMatcher MEMBER = new OrRequestMatcher(
            withDefaults().matcher(GET, "/api/v1/delegations/{delegationId}/tasks"),
            withDefaults().matcher(POST, "/api/v1/delegations/{delegationId}/handovers"),
            withDefaults().matcher(GET, "/api/v1/handovers"),
            withDefaults().matcher(GET, "/api/v1/handovers/{handoverId}"),
            withDefaults().matcher(POST, "/api/v1/handovers/{handoverId}/end"),
            withDefaults().matcher(GET, "/api/v1/me/access-logs"),
            withDefaults().matcher(GET, "/api/v1/me/notifications"),
            withDefaults().matcher(GET, "/api/v1/me/notifications/settings"),
            withDefaults().matcher(PUT, "/api/v1/me/notifications/settings"),
            withDefaults().matcher(PUT, "/api/v1/me/notifications/{notificationId}/read"));

    private static final RequestMatcher LINK = new OrRequestMatcher(
            withDefaults().matcher(GET, "/api/v1/guest/request"),
            withDefaults().matcher(POST, "/api/v1/guest/request/decision"),
            withDefaults().matcher(GET, "/api/v1/guest/request/work"),
            withDefaults().matcher(POST, "/api/v1/guest/request/records"));

    @Bean
    @Order(1)
    SecurityFilterChain taskLinkChain(HttpSecurity http,
            @Qualifier("taskLinkWebConfig") ObjectProvider<WebMvcConfigurer> linkConfig,
            ObjectProvider<UrlBasedCorsConfigurationSource> cors) throws Exception {
        // #29가 헤더를 읽고 업무 트랜잭션에서 토큰과 권한을 검증한다. 회원 JWT 필터는 거치지 않는다.
        configureApi(http, LINK, cors);
        if (linkConfig.getIfAvailable() == null) {
            return http.authorizeHttpRequests(auth -> auth.anyRequest().denyAll()).build();
        }
        return http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll()).build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain handoverMemberChain(HttpSecurity http,
            @Qualifier("jwtDecoder") ObjectProvider<JwtDecoder> decoder,
            ObjectProvider<UrlBasedCorsConfigurationSource> cors) throws Exception {
        configureApi(http, MEMBER, cors);
        AuthenticationEntryPoint unauthorized = (request, response, failure) -> {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("""
                    {"code":"AUTH_REQUIRED","message":"로그인 정보가 유효하지 않습니다.","traceId":"tr_%s"}
                    """.formatted(UUID.randomUUID()));
        };
        http.exceptionHandling(errors -> errors.authenticationEntryPoint(unauthorized));

        // #14의 서명·만료·세션 회수·회원 상태 검증기를 사용한다. 미연동 시 인증을 우회하지 않는다.
        JwtDecoder memberDecoder = decoder.getIfAvailable();
        if (memberDecoder == null) {
            return http.authorizeHttpRequests(auth -> auth.anyRequest().denyAll()).build();
        }
        var bearer = new BearerTokenAuthenticationConverter();
        return http.oauth2ResourceServer(server -> server
                        .jwt(jwt -> jwt.decoder(memberDecoder))
                        .authenticationEntryPoint(unauthorized)
                        .authenticationConverter(request -> {
                            var headers = request.getHeaders(HttpHeaders.AUTHORIZATION);
                            if (headers.hasMoreElements()) {
                                headers.nextElement();
                                if (headers.hasMoreElements()) {
                                    throw new InvalidBearerTokenException("Multiple authorization headers");
                                }
                            }
                            return bearer.convert(request);
                        }))
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .build();
    }

    private void configureApi(HttpSecurity http, RequestMatcher routes,
                              ObjectProvider<UrlBasedCorsConfigurationSource> cors) throws Exception {
        // 쿠키 인증을 사용하지 않는 명시된 메서드만 예외로 둔다. OPTIONS는 기존 #69 체인이 처리한다.
        http.securityMatcher(routes)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.ignoringRequestMatchers(routes));
        var policy = cors.getIfAvailable();
        if (policy != null) {
            http.cors(config -> config.configurationSource(policy));
        }
    }
}
