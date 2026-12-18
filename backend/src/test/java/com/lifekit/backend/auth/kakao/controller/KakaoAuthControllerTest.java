package com.lifekit.backend.auth.kakao.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.auth.entity.PhoneVerification;
import com.lifekit.backend.auth.entity.VerificationPurpose;
import com.lifekit.backend.auth.kakao.service.KakaoClient;
import com.lifekit.backend.auth.kakao.service.KakaoTokenUtil;
import com.lifekit.backend.auth.repository.PhoneVerificationRepository;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "AUTH_OTP_SECRET=test-only-secret-for-phone-verification",
        "LIFE_KIT_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "LIFE_KIT_DATA_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "LIFE_KIT_TERMS_VERSION=test-1",
        "LIFE_KIT_PRIVACY_VERSION=test-1"
})
@AutoConfigureMockMvc
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(
        named = "TEST_DB_URL",
        matches = "^jdbc:mysql://localhost:3306/life_kit_test(?:\\?.*)?$")
class KakaoAuthControllerTest {

    private static final String BASE_URL = "/api/v1/auth/kakao";

    private static final String OTP_SECRET =
            "test-only-secret-for-phone-verification";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PhoneVerificationRepository verificationRepository;

    @MockitoBean
    private KakaoClient kakaoClient;

    private Long kakaoUserId;
    private String phone;

    private final List<String> cookieHashes = new ArrayList<>();

    @BeforeEach
    void setUp() {
        kakaoUserId = ThreadLocalRandom.current()
                .nextLong(1000000000000L, Long.MAX_VALUE);

        String candidate;

        do {
            candidate = String.format(
                    Locale.ROOT,
                    "010%08d",
                    ThreadLocalRandom.current().nextInt(100000000));

        } while (userRepository.existsByPhoneNumber(candidate)
                || jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM phone_verifications WHERE phone_number = ?",
                Long.class,
                candidate) > 0);

        phone = candidate;

        when(kakaoClient.authorizationUrl(anyString()))
                .thenAnswer(invocation ->
                        "https://kauth.kakao.com/oauth/authorize?state="
                                + invocation.getArgument(0, String.class));

        when(kakaoClient.exchangeUserId(anyString()))
                .thenReturn(kakaoUserId);
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update(
                "DELETE FROM kakao_signup_tokens WHERE kakao_user_id = ?",
                kakaoUserId);

        jdbcTemplate.update(
                "DELETE FROM kakao_accounts WHERE kakao_user_id = ?",
                kakaoUserId);

        if (phone != null) {
            jdbcTemplate.update(
                    """
                    DELETE FROM user_consents
                    WHERE user_id IN (
                      SELECT id FROM users WHERE phone_number = ?
                    )
                    """,
                    phone);

            jdbcTemplate.update(
                    "DELETE FROM users WHERE phone_number = ?", phone);

            jdbcTemplate.update(
                    "DELETE FROM phone_verifications WHERE phone_number = ?",
                    phone);
        }

        for (String hash : cookieHashes) {
            jdbcTemplate.update(
                    "DELETE FROM kakao_auth_flows WHERE cookie_hash = ?", hash);
        }

        cookieHashes.clear();
    }

    @Test
    void missingCookieIsRejected() throws Exception {
        mockMvc.perform(post(BASE_URL + "/exchange")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                {
                  "code": "test-code",
                  "state": "test-state"
                }
                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("KAKAO_INVALID_FLOW"));

        verify(kakaoClient, never()).exchangeUserId(anyString());
    }

    @Test
    void mismatchedStateIsRejected() throws Exception {
        StartedFlow flow = startFlow();

        mockMvc.perform(post(BASE_URL + "/exchange")
                        .cookie(new Cookie("lk_kakao", flow.cookieToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                {
                  "code": "test-code",
                  "state": "%s"
                }
                """.formatted(KakaoTokenUtil.randomToken())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("KAKAO_INVALID_FLOW"));

        verify(kakaoClient, never()).exchangeUserId(anyString());
    }

    @Test
    void authenticationFlowCannotBeReused() throws Exception {
        StartedFlow flow = startFlow();

        exchange(flow)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.signupToken").isNotEmpty());

        exchange(flow)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("KAKAO_INVALID_FLOW"));
    }

    @Test
    void kakaoSignupAndLoginSucceed() throws Exception {
        String signupToken = issueSignupToken();
        String proofToken = createProofToken();

        String body = signupBody(signupToken, proofToken);

        mockMvc.perform(post(BASE_URL + "/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.member.accountType").value("GENERAL"));

        User user = userRepository.findByPhoneNumber(phone)
                .orElseThrow();

        assertThat(user.getPasswordHash()).isNull();

        Long consentCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_consents WHERE user_id = ?",
                Long.class,
                user.getId());

        assertThat(consentCount).isEqualTo(2L);

        mockMvc.perform(post(BASE_URL + "/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("KAKAO_SIGNUP_EXPIRED"));

        exchange(startFlow())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.member.userId").value(user.getPublicId()));
    }

    @Test
    void duplicatePhoneIsRejected() throws Exception {
        User existingUser = userRepository.saveAndFlush(
                new User(
                        "기존 회원",
                        phone,
                        "test-password-hash",
                        AccountType.GENERAL,
                        KakaoTokenUtil.now()));

        String signupToken = issueSignupToken();
        String proofToken = createProofToken();

        mockMvc.perform(post(BASE_URL + "/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(signupBody(signupToken, proofToken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_IN_USE"));

        assertThat(userRepository.findByPhoneNumber(phone)
                .orElseThrow().getId())
                .isEqualTo(existingUser.getId());

        Long accountCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM kakao_accounts WHERE kakao_user_id = ?",
                Long.class,
                kakaoUserId);

        assertThat(accountCount).isZero();
    }

    private StartedFlow startFlow() throws Exception {
        MvcResult result = mockMvc.perform(post(BASE_URL + "/start"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorizationUrl").isNotEmpty())
                .andReturn();

        String header = result.getResponse().getHeader("Set-Cookie");

        assertThat(header)
                .contains("HttpOnly", "Secure", "SameSite=Lax", "Max-Age=300");

        String cookieToken = header
                .split(";", 2)[0]
                .substring("lk_kakao=".length());

        cookieHashes.add(KakaoTokenUtil.hash(cookieToken));

        String url = JsonPath.read(
                result.getResponse().getContentAsString(),
                "$.authorizationUrl");

        String state = url.substring(url.indexOf("state=") + 6);

        return new StartedFlow(cookieToken, state);
    }

    private org.springframework.test.web.servlet.ResultActions exchange(
            StartedFlow flow) throws Exception {

        return mockMvc.perform(post(BASE_URL + "/exchange")
                .cookie(new Cookie("lk_kakao", flow.cookieToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
            {
              "code": "test-code",
              "state": "%s"
            }
            """.formatted(flow.state())));
    }

    private String issueSignupToken() throws Exception {
        MvcResult result = exchange(startFlow())
                .andExpect(status().isAccepted())
                .andReturn();

        return JsonPath.read(
                result.getResponse().getContentAsString(),
                "$.signupToken");
    }

    private String createProofToken() throws Exception {
        String proofToken = KakaoTokenUtil.randomToken();
        LocalDateTime now = KakaoTokenUtil.now();

        PhoneVerification verification = new PhoneVerification(
                "ch_" + UUID.randomUUID(),
                phone,
                VerificationPurpose.SIGNUP,
                "test-code-hash",
                now,
                now.plusMinutes(3));

        Mac mac = Mac.getInstance("HmacSHA256");

        mac.init(new SecretKeySpec(
                OTP_SECRET.getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"));

        String proofHash = HexFormat.of().formatHex(
                mac.doFinal(
                        ("proof:" + proofToken)
                                .getBytes(StandardCharsets.UTF_8)));

        verification.verify(proofHash, now.plusMinutes(5), now);

        verificationRepository.saveAndFlush(verification);

        return proofToken;
    }

    private String signupBody(String signupToken, String proofToken) {
        return """
        {
          "signupToken": "%s",
          "name": "카카오 테스트",
          "proofToken": "%s",
          "termsAccepted": true,
          "privacyAccepted": true
        }
        """.formatted(signupToken, proofToken);
    }

    private record StartedFlow(String cookieToken, String state) {}
}
