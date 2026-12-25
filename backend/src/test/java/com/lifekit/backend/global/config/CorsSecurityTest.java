package com.lifekit.backend.global.config;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.http.HttpHeaders.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.auth.controller.PhoneAuthExceptionHandler;
import com.lifekit.backend.auth.controller.PhoneVerificationController;
import com.lifekit.backend.auth.controller.SignupController;
import com.lifekit.backend.auth.service.SignupService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(controllers = {SignupController.class, PhoneVerificationController.class}, properties = {
        "CORS_ALLOWED_ORIGINS=https://life-kit-front.vercel.app,http://localhost:5173",
        "CORS_MAX_AGE=3600"
})
@ActiveProfiles("local")
// #46 문자 링크용 응답 처리기와 분리하고 실제 보안 설정과 회원가입 오류 응답을 검증한다.
@ContextConfiguration(classes = {SecurityConfig.class, SignupController.class,
        PhoneVerificationController.class, PhoneAuthExceptionHandler.class})
class CorsSecurityTest {

    @MockitoBean JwtDecoder jwtDecoder;

    private static final String FRONT = "https://life-kit-front.vercel.app";
    private static final String RECORDS = "/api/v1/guest/request/records";

    @Autowired MockMvc mvc;
    @MockitoBean SignupService signup;
    // MVC가 잘못된 본문을 거부하는 단계까지만 검증해 회원·대리인 인증 서비스와 문자 발송을 격리한다.
    @MockitoBean PhoneVerificationController verification;

    @ParameterizedTest
    @ValueSource(strings = {FRONT, "http://localhost:5173"})
    void exposesRetryAfterWithoutCreatingADelay(String origin) throws Exception {
        // CORS는 읽을 수 있는 헤더만 지정한다. 실제 대기 시간은 인증번호 서비스에서 결정한다.
        mvc.perform(post("/api/v1/auth/challenges").header(ORIGIN, origin)
                        .contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                .andExpect(header().string(ACCESS_CONTROL_EXPOSE_HEADERS, RETRY_AFTER))
                .andExpect(header().doesNotExist(RETRY_AFTER))
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_CREDENTIALS));
        mvc.perform(post("/api/v1/auth/verifications").header(ORIGIN, origin)
                        .contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(ACCESS_CONTROL_EXPOSE_HEADERS, RETRY_AFTER))
                .andExpect(header().doesNotExist(RETRY_AFTER));
        verifyNoInteractions(verification);
    }

    private MockHttpServletRequestBuilder preflight(String path, String origin, String method) {
        return options(path).header(ORIGIN, origin).header(ACCESS_CONTROL_REQUEST_METHOD, method);
    }

    @Test
    void preflightWithBearerAndIdempotencyNeedsNoAuthentication() throws Exception {
        mvc.perform(preflight(RECORDS, FRONT, "POST")
                        .header(ACCESS_CONTROL_REQUEST_HEADERS, "authorization, content-type, idempotency-key, accept"))
                .andExpect(status().isOk())
                .andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, FRONT))
                .andExpect(header().string(ACCESS_CONTROL_ALLOW_METHODS, containsString("POST")))
                .andExpect(header().string(ACCESS_CONTROL_ALLOW_HEADERS, "authorization, content-type, idempotency-key, accept"))
                .andExpect(header().string(ACCESS_CONTROL_MAX_AGE, "3600"))
                .andExpect(header().string(ACCESS_CONTROL_EXPOSE_HEADERS, RETRY_AFTER))
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_CREDENTIALS));
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "POST", "PUT", "DELETE"})
    void supportsLocalFrontend(String method) throws Exception {
        String origin = "http://localhost:5173";
        mvc.perform(preflight("/api/v1/me", origin, method))
                .andExpect(status().isOk()).andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, origin));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://life-kit-front.vercel.app.example", "https://preview.vercel.app",
            "http://life-kit-front.vercel.app", "http://localhost:8081", "null"})
    void rejectsUnlistedOrigins(String origin) throws Exception {
        mvc.perform(post("/api/v1/auth/challenges").header(ORIGIN, origin))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_ORIGIN))
                .andExpect(header().doesNotExist(ACCESS_CONTROL_EXPOSE_HEADERS));
        mvc.perform(preflight(RECORDS, origin, "POST"))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_ORIGIN));
        mvc.perform(post("/api/v1/auth/signup").header(ORIGIN, origin))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @Test
    void rejectsUnsupportedMethodAndHeader() throws Exception {
        mvc.perform(preflight(RECORDS, FRONT, "PATCH")).andExpect(status().isForbidden());
        mvc.perform(preflight(RECORDS, FRONT, "POST").header(ACCESS_CONTROL_REQUEST_HEADERS, "X-Unknown"))
                .andExpect(status().isForbidden());
    }

    @Test
    void pathsOutsideApiGetNoCorsPermission() throws Exception {
        // 사전 요청에 허용 출처가 없으면 브라우저는 실제 요청을 보낼 수 없다.
        mvc.perform(preflight("/private", FRONT, "GET"))
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_ORIGIN))
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_METHODS));
        mvc.perform(get("/private").header(ORIGIN, FRONT))
                .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @ParameterizedTest
    @ValueSource(strings = {"start", "exchange"})
    void allowsCredentialsForKakaoFlow(String action) throws Exception {
        // 인증 시도와 교환 모두 미허용 출처의 실제 요청을 컨트롤러 진입 전에 거부한다.
        mvc.perform(post("/api/v1/auth/kakao/" + action).header(ORIGIN, "https://other.example"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_ORIGIN))
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_CREDENTIALS))
                .andExpect(header().doesNotExist("Set-Cookie"));
        mvc.perform(preflight("/api/v1/auth/kakao/" + action, FRONT, "POST"))
                .andExpect(status().isOk()).andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, FRONT))
                .andExpect(header().string(ACCESS_CONTROL_EXPOSE_HEADERS, RETRY_AFTER))
                .andExpect(header().string(ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));
    }

    @Test
    void allowedOriginDoesNotBypassAuthorization() throws Exception {
        mvc.perform(get("/api/v1/me").header(ORIGIN, FRONT))
                .andExpect(status().isUnauthorized()).andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, FRONT));
        mvc.perform(options(RECORDS).header(ORIGIN, FRONT)).andExpect(status().isForbidden());
        mvc.perform(preflight("/api/v1/auth/kakao/signup", FRONT, "POST"))
                .andExpect(status().isOk()).andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_CREDENTIALS));
    }

    @Test
    void signupValidationStillRunsWithAndWithoutOrigin() throws Exception {
        // 잘못된 본문은 기존 회원가입 검증에서 거부되고 실제 회원은 생성되지 않는다.
        mvc.perform(post("/api/v1/auth/signup").contentType("application/json").content("{}").header(ORIGIN, FRONT))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                .andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, FRONT))
                .andExpect(header().string(ACCESS_CONTROL_EXPOSE_HEADERS, RETRY_AFTER));
        mvc.perform(post("/api/v1/auth/signup").contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
                .andExpect(header().doesNotExist(ACCESS_CONTROL_ALLOW_ORIGIN));
    }
}
