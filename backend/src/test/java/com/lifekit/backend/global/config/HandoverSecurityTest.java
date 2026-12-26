package com.lifekit.backend.global.config;

import static org.mockito.Mockito.*;
import static org.springframework.http.HttpHeaders.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@WebMvcTest(HandoverSecurityTest.Probe.class)
@ContextConfiguration(classes = {HandoverSecurityTest.Fallback.class, HandoverSecurityConfig.class,
        HandoverSecurityTest.Probe.class, HandoverSecurityTest.LinkAdapter.class})
class HandoverSecurityTest {

    @Autowired MockMvc mvc;
    @MockitoBean(name = "jwtDecoder") JwtDecoder decoder;

    // 필터 체인 선택만 검증한다. 실제 문자 링크의 권한 판정은 #29의 인터셉터와 서비스가 담당한다.
    @TestConfiguration(proxyBeanMethods = false)
    static class LinkAdapter {
        @Bean WebMvcConfigurer taskLinkWebConfig() {
            return new WebMvcConfigurer() {};
        }
    }

    // 기본 체인으로 넘어가는 요청을 구분하기 위한 필터 단위 테스트 전용 설정이다.
    @TestConfiguration(proxyBeanMethods = false)
    static class Fallback {
        @Bean
        SecurityFilterChain denyOthers(HttpSecurity http) throws Exception {
            return http.authorizeHttpRequests(auth -> auth.anyRequest().denyAll()).build();
        }
    }

    @TestComponent
    @RestController
    static class Probe {
        @RequestMapping("/api/v1/**")
        String principal(Principal principal) {
            return principal == null ? "anonymous" : principal.getName();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "GET,/api/v1/delegations/dl_a/tasks",
            "POST,/api/v1/delegations/dl_a/handovers",
            "GET,/api/v1/handovers",
            "GET,/api/v1/handovers/ho_a",
            "POST,/api/v1/handovers/ho_a/end",
            "PUT,/api/v1/me/tasks/tk_test/delegate-permission",
            "GET,/api/v1/me/access-logs",
            "GET,/api/v1/me/notifications",
            "GET,/api/v1/me/notifications/settings",
            "PUT,/api/v1/me/notifications/settings",
            "PUT,/api/v1/me/notifications/nt_a/read"
    })
    void requiresMemberBearerForEachRoute(String method, String path) throws Exception {
        var token = UUID.randomUUID().toString();
        when(decoder.decode(token)).thenReturn(Jwt.withTokenValue(token).header("alg", "HS256")
                .subject("member").audience(List.of("life-kit-member")).build());
        mvc.perform(request(HttpMethod.valueOf(method), path).header(AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(content().string("member"));
        mvc.perform(request(HttpMethod.valueOf(method), path).param("access_token", token))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"))
                .andExpect(header().string(WWW_AUTHENTICATE, "Bearer"))
                .andExpect(header().string(CACHE_CONTROL, "no-store"));
        verify(decoder).decode(token);
    }

    @ParameterizedTest
    @CsvSource({
            "GET,/api/v1/guest/request",
            "GET,/api/v1/guest/request/work",
            "POST,/api/v1/guest/request/decision",
            "POST,/api/v1/guest/request/records"
    })
    void routesLinkBearerToMvcWithoutMemberAuthentication(String method, String path) throws Exception {
        mvc.perform(request(HttpMethod.valueOf(method), path).header(AUTHORIZATION, "Bearer " + UUID.randomUUID()))
                .andExpect(status().isOk()).andExpect(content().string("anonymous"));
        verifyNoInteractions(decoder);
    }

    @Test
    void rejectsAmbiguousCredentialsAndDoesNotExposeDecoderErrors() throws Exception {
        String token = UUID.randomUUID().toString();
        String path = "/api/v1/handovers";
        mvc.perform(get(path).header(AUTHORIZATION, "Bearer " + token, "Bearer " + token))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        verifyNoInteractions(decoder);
        when(decoder.decode(token)).thenThrow(new BadJwtException("internal detail"));
        mvc.perform(get(path).header(AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"))
                .andExpect(jsonPath("$.message").value("로그인 정보가 유효하지 않습니다."))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @ParameterizedTest
    @CsvSource({"GET,/api/v1/guest/request/decision", "POST,/api/v1/guest/request",
            "GET,/api/v1/guest/request/unknown", "DELETE,/api/v1/handovers/ho_a",
            "POST,/api/v1/me/notifications/settings", "PUT,/api/v1/me/access-logs",
            "GET,/api/v1/me/notifications/settings/unknown", "GET,/api/v1/me/access-logs/unknown"})
    void doesNotOpenOtherPathsOrMethods(String method, String path) throws Exception {
        mvc.perform(request(HttpMethod.valueOf(method), path)).andExpect(status().isForbidden());
        verifyNoInteractions(decoder);
    }
}
