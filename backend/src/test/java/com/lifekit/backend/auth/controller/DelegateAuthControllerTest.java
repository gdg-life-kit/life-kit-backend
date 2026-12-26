package com.lifekit.backend.auth.controller;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lifekit.backend.auth.dto.ChallengeRequest;
import com.lifekit.backend.auth.dto.VerifyRequest;
import com.lifekit.backend.auth.entity.VerificationPurpose;
import com.lifekit.backend.auth.service.PhoneVerificationService;
import com.lifekit.backend.auth.service.VerificationSmsSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "AUTH_OTP_SECRET=test-only-secret-for-phone-verification",
        "LIFE_KIT_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "LIFE_KIT_TERMS_VERSION=test-terms",
        "LIFE_KIT_PRIVACY_VERSION=test-privacy"
})
@AutoConfigureMockMvc
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(named = "TEST_DB_URL",
        matches = "jdbc:mysql://[^/]+/life_kit_test(?:\\?.*)?")
class DelegateAuthControllerTest {

    @Autowired MockMvc mvc;
    @Autowired PhoneVerificationService verification;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean VerificationSmsSender sms;

    private ResultActions authenticate(String proof) throws Exception {
        return mvc.perform(post("/api/v1/auth/delegate-sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"Delegate","proofToken":"%s","termsAccepted":true,"privacyAccepted":true}
                        """.formatted(proof)));
    }

    @Test
    void delegateProofIssuesTokenOnlyOnce() throws Exception {
        checkProof("01000000123", VerificationPurpose.DELEGATE_AUTH);
    }

    @Test
    void signupProofCannotCreateDelegateSession() throws Exception {
        checkProof("01000000124", VerificationPurpose.SIGNUP);
    }

    private void checkProof(String phone, VerificationPurpose purpose) throws Exception {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE phone_number = ?", Integer.class, phone) != 0) {
            throw new IllegalStateException("Delegate test phone is already in use");
        }
        var challenge = verification.sendCode(new ChallengeRequest(phone, purpose));
        try {
            var code = ArgumentCaptor.forClass(String.class);
            verify(sms).sendCode(eq(phone), code.capture());
            String proof = verification.verifyCode(
                    new VerifyRequest(challenge.challengeId(), code.getValue())).proofToken();
            if (purpose == VerificationPurpose.DELEGATE_AUTH) {
                authenticate(proof)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.member.accountType").value("DELEGATE_ONLY"))
                        .andExpect(jsonPath("$.accessToken").isNotEmpty());
            }
            authenticate(proof)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_PROOF"))
                    .andExpect(jsonPath("$.accessToken").doesNotExist());
        } finally {
            jdbc.update("""
                    DELETE c FROM user_consents c JOIN users u ON u.id = c.user_id
                    WHERE u.phone_number = ? AND u.account_type = 'DELEGATE_ONLY'
                    """, phone);
            jdbc.update("DELETE FROM users WHERE phone_number = ? AND account_type = 'DELEGATE_ONLY'", phone);
            jdbc.update("DELETE FROM phone_verifications WHERE challenge_id = ?", challenge.challengeId());
        }
    }
}
