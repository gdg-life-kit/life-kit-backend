package com.lifekit.backend.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.lifekit.backend.auth.dto.ChallengeRequest;
import com.lifekit.backend.auth.entity.VerificationPurpose;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "AUTH_OTP_SECRET=test-only-secret-for-phone-verification"
})
@ActiveProfiles("local")
@ExtendWith(OutputCaptureExtension.class)
@EnabledIfEnvironmentVariable(
        named = "TEST_DB_URL",
        matches = "jdbc:mysql://[^/]+/life_kit_test(?:\\?.*)?")
class PhoneVerificationServiceTest {

    private static final String COMMIT_PHONE = "01000000103";
    private static final String ROLLBACK_PHONE = "01000000104";

    @Autowired
    private PhoneVerificationService verificationService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private VerificationSmsSender smsSender;

    @BeforeEach
    @AfterEach
    void cleanTestRows() {
        jdbcTemplate.update(
                """
                DELETE FROM phone_verifications
                WHERE phone_number IN (?, ?)
                """,
                COMMIT_PHONE,
                ROLLBACK_PHONE);
    }

    @Test
    void sendsCodeAfterCommitWithoutLoggingCode(CapturedOutput output) {
        TransactionTemplate transaction =
                new TransactionTemplate(transactionManager);

        transaction.executeWithoutResult(status -> {
            verificationService.sendCode(
                    new ChallengeRequest(COMMIT_PHONE, VerificationPurpose.SIGNUP));

            verifyNoInteractions(smsSender);
        });

        ArgumentCaptor<String> codeCaptor =
                ArgumentCaptor.forClass(String.class);

        verify(smsSender).sendCode(
                eq(COMMIT_PHONE), codeCaptor.capture());

        String code = codeCaptor.getValue();

        assertThat(code).matches("[0-9]{6}");
        assertThat(output.getAll().contains(code)).isFalse();
        assertThat(output.getAll()).doesNotContain("[LOCAL SMS]");
    }

    @Test
    void doesNotSendCodeWhenTransactionRollsBack() {
        TransactionTemplate transaction =
                new TransactionTemplate(transactionManager);

        transaction.executeWithoutResult(status -> {
            verificationService.sendCode(
                    new ChallengeRequest(ROLLBACK_PHONE, VerificationPurpose.SIGNUP));

            status.setRollbackOnly();
        });

        verifyNoInteractions(smsSender);

        Integer count = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM phone_verifications
                WHERE phone_number = ?
                """,
                Integer.class,
                ROLLBACK_PHONE);

        assertThat(count).isZero();
    }
}
