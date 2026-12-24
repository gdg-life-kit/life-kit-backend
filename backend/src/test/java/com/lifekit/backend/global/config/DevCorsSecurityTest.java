package com.lifekit.backend.global.config;

import static org.springframework.http.HttpHeaders.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.auth.controller.PhoneAuthExceptionHandler;
import com.lifekit.backend.auth.controller.SignupController;
import com.lifekit.backend.auth.service.SignupService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = SignupController.class, properties = {
        "CORS_ALLOWED_ORIGINS=https://life-kit-front.vercel.app,http://localhost:5173",
        "CORS_MAX_AGE=600"
})
@ActiveProfiles("dev")
// #46 문자 링크용 응답 처리기와 분리하고 실제 보안 설정과 회원가입 오류 응답을 검증한다.
@ContextConfiguration(classes = {SecurityConfig.class, SignupController.class, PhoneAuthExceptionHandler.class})
class DevCorsSecurityTest {

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    org.springframework.security.oauth2.jwt.JwtDecoder jwtDecoder;

    private static final String LOCAL = "http://localhost:5173";
    private static final String SIGNUP = "/api/v1/auth/signup";

    @Autowired MockMvc mvc;
    @MockitoBean SignupService signup;

    @ParameterizedTest
    @ValueSource(strings = {LOCAL, "https://life-kit-front.vercel.app"})
    void acceptsPreflightAndExposesValidationErrors(String origin) throws Exception {
        mvc.perform(options(SIGNUP).header(ORIGIN, origin)
                        .header(ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(ACCESS_CONTROL_REQUEST_HEADERS, "content-type, authorization, idempotency-key"))
                .andExpect(status().isOk())
                .andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                .andExpect(header().string(ACCESS_CONTROL_MAX_AGE, "600"))
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_CREDENTIALS));

        mvc.perform(post(SIGNUP).header(ORIGIN, origin).contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                .andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, origin));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8081", "http://127.0.0.1:5173", "https://localhost.example"})
    void rejectsUnlistedOrigins(String origin) throws Exception {
        mvc.perform(options(SIGNUP).header(ORIGIN, origin).header(ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_ORIGIN));
        mvc.perform(post(SIGNUP).header(ORIGIN, origin))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @ParameterizedTest
    @ValueSource(strings = {LOCAL, "https://life-kit-front.vercel.app"})
    void permitsBearerPreflightForBothAuthenticationChains(String origin) throws Exception {
        for (String path : new String[]{"/api/v1/me/notifications", "/api/v1/guest/request"}) {
            mvc.perform(options(path).header(ORIGIN, origin)
                            .header(ACCESS_CONTROL_REQUEST_METHOD, "GET")
                            .header(ACCESS_CONTROL_REQUEST_HEADERS, "Authorization"))
                    .andExpect(status().isOk())
                    .andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                    .andExpect(header().string(ACCESS_CONTROL_ALLOW_HEADERS, "Authorization"))
                    .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_CREDENTIALS))
                    .andExpect(header().doesNotExist(SET_COOKIE));
        }
    }

    @Test
    void localFrontendStillRequiresAuthorization() throws Exception {
        mvc.perform(get("/api/v1/me").header(ORIGIN, LOCAL))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, LOCAL))
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_CREDENTIALS));
    }
}
