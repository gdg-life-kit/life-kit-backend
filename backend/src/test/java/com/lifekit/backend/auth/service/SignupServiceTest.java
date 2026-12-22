package com.lifekit.backend.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lifekit.backend.auth.dto.ChallengeRequest;
import com.lifekit.backend.auth.dto.ChallengeResponse;
import com.lifekit.backend.auth.dto.SignupRequest;
import com.lifekit.backend.auth.dto.VerifyRequest;
import com.lifekit.backend.auth.entity.VerificationPurpose;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "AUTH_OTP_SECRET=test-only-secret-for-phone-verification",
        "LIFE_KIT_TERMS_VERSION=test-terms-1",
        "LIFE_KIT_PRIVACY_VERSION=test-privacy-1"
})
@AutoConfigureMockMvc
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(
        named = "TEST_DB_URL",
        matches = "jdbc:mysql://[^/]+/life_kit_test(?:\\?.*)?")
class SignupServiceTest {

    private static final String ROLLBACK_PHONE = "01000000105";
    private static final String SUCCESS_PHONE = "01000000106";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private PhoneVerificationService verificationService;

    @MockitoSpyBean
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private VerificationSmsSender smsSender;

    @BeforeEach
    @AfterEach
    void cleanTestRows() {
        jdbcTemplate.update(
                """
                DELETE uc FROM user_consents uc
                JOIN users u ON uc.user_id = u.id
                WHERE u.phone_number IN (?, ?)
                """,
                ROLLBACK_PHONE,
                SUCCESS_PHONE);

        jdbcTemplate.update(
                "DELETE FROM users WHERE phone_number IN (?, ?)",
                ROLLBACK_PHONE,
                SUCCESS_PHONE);

        jdbcTemplate.update(
                "DELETE FROM phone_verifications WHERE phone_number IN (?, ?)",
                ROLLBACK_PHONE,
                SUCCESS_PHONE);
    }

    @Test
    void rollsBackEverythingWhenPrivacyConsentSaveFails() {
        String proofToken = issueProof(ROLLBACK_PHONE);
        AtomicReference<Long> failedUserId = failPrivacyConsent();

        assertThatThrownBy(() -> signupService.signup(
                signupRequest(proofToken)))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(failedUserId.get()).isNotNull();

        Integer userCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE phone_number = ?",
                Integer.class,
                ROLLBACK_PHONE);

        Integer consentCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM user_consents WHERE user_id = ?",
                Integer.class,
                failedUserId.get());

        LocalDateTime consumedAt = jdbcTemplate.queryForObject(
                """
                SELECT consumed_at FROM phone_verifications
                WHERE phone_number = ? AND purpose = 'SIGNUP'
                """,
                LocalDateTime.class,
                ROLLBACK_PHONE);

        assertThat(userCount).isZero();
        assertThat(consentCount).isZero();
        assertThat(consumedAt).isNull();
    }

    @Test
    void rejectsProofReuseAfterSuccessfulSignup() {
        String proofToken = issueProof(SUCCESS_PHONE);

        signupService.signup(signupRequest(proofToken));

        assertThatThrownBy(() ->
                signupService.signup(signupRequest(proofToken)))
                .isInstanceOf(AuthException.class)
                .hasMessageContaining("사용할 수 없는 인증 증표");

        Integer userCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE phone_number = ?",
                Integer.class,
                SUCCESS_PHONE);

        assertThat(userCount).isEqualTo(1);
    }

    @Test
    void privacyConsentFailureReturnsInternalError() throws Exception {
        String proof = issueProof(ROLLBACK_PHONE);
        AtomicReference<Long> failedUserId = failPrivacyConsent();

        postSignup(proof)
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("요청을 처리하지 못했습니다. 잠시 후 다시 시도해 주세요."))
                .andExpect(jsonPath("$.traceId").isNotEmpty());

        assertThat(failedUserId.get()).isNotNull();
    }

    @Test
    void immediateChallengeRetryReturnsTooManyRequests() throws Exception {
        String body = """
                {"phone":"%s","purpose":"SIGNUP"}
                """.formatted(SUCCESS_PHONE);
        mockMvc.perform(post("/api/v1/auth/challenges")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted());

        mockMvc.perform(post("/api/v1/auth/challenges")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"))
                .andExpect(jsonPath("$.message").value("60초 후 다시 요청해 주세요."))
                .andExpect(jsonPath("$.traceId").isNotEmpty());

        verify(smsSender).sendCode(eq(SUCCESS_PHONE), anyString());
    }

    @Test
    void existingPhoneReturnsPhoneInUse() throws Exception {
        String proof = issueProof(SUCCESS_PHONE);
        jdbcTemplate.update("""
                INSERT INTO users (public_id, name, phone_number, account_type, created_at, updated_at)
                VALUES (?, ?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, "u_" + java.util.UUID.randomUUID(), "기존 회원", SUCCESS_PHONE, "GENERAL");

        postSignup(proof)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHONE_IN_USE"))
                .andExpect(jsonPath("$.message").value("이미 가입된 휴대폰 번호입니다."))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    private ResultActions postSignup(String proof) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/signup")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"test","proofToken":"%s","password":"TestPassword123!",
                         "termsAccepted":true,"privacyAccepted":true}
                        """.formatted(proof)));
    }

    private AtomicReference<Long> failPrivacyConsent() {
        AtomicReference<Long> failedUserId = new AtomicReference<>();

        doAnswer(invocation -> {
            Long userId = invocation.getArgument(1);
            failedUserId.set(userId);

            Integer termsCount = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*) FROM user_consents
                    WHERE user_id = ? AND consent_type = 'TERMS'
                    """,
                    Integer.class,
                    userId);

            assertThat(termsCount).isEqualTo(1);

            throw new DataIntegrityViolationException(
                    "Test-only privacy consent failure");

        }).when(jdbcTemplate).update(
                anyString(),
                anyLong(),
                eq("PRIVACY"),
                anyString(),
                eq(true),
                any(LocalDateTime.class));

        return failedUserId;
    }

    private String issueProof(String phone) {
        ChallengeResponse challenge = verificationService.sendCode(
                new ChallengeRequest(phone, VerificationPurpose.SIGNUP));

        ArgumentCaptor<String> codeCaptor =
                ArgumentCaptor.forClass(String.class);

        verify(smsSender).sendCode(
                eq(phone), codeCaptor.capture());

        return verificationService.verifyCode(
                        new VerifyRequest(
                                challenge.challengeId(),
                                codeCaptor.getValue()))
                .proofToken();
    }

    private SignupRequest signupRequest(String proofToken) {
        return new SignupRequest(
                "테스트 회원",
                proofToken,
                "TestPassword123!",
                true,
                true);
    }
}
