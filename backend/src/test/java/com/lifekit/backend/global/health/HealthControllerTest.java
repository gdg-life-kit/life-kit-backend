package com.lifekit.backend.global.health;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.global.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;

@WebMvcTest(HealthController.class)
// #46 문자 링크용 응답 처리기 없이 실제 보안 필터와 상태 확인 경로만 검증한다.
@ContextConfiguration(classes = {SecurityConfig.class, HealthController.class})
class HealthControllerTest {

    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder jwtDecoder;

    @Test
    void exposesOnlyApplicationStatusWithoutAuthentication() throws Exception {
        mvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Retry-After"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("{\"status\":\"UP\"}", JsonCompareMode.STRICT));
    }

    @Test
    void deniesOtherMethodsAndNestedPaths() throws Exception {
        mvc.perform(post("/health")).andExpect(status().isForbidden());
        mvc.perform(head("/health")).andExpect(deniesAnonymousAccess());
        mvc.perform(get("/health/details")).andExpect(deniesAnonymousAccess());
        mvc.perform(get("/api/v1/me")).andExpect(deniesAnonymousAccess());
    }

    private ResultMatcher deniesAnonymousAccess() {
        // 기본 보안 설정은 403, 회원 JWT 통합 후에는 Bearer 인증을 요구하는 401을 반환한다.
        return result -> {
            if (result.getResponse().getStatus() == 401) {
                header().string("WWW-Authenticate", "Bearer").match(result);
            } else {
                status().isForbidden().match(result);
            }
        };
    }
}
