package com.lifekit.backend.auth.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.lifekit.backend.auth.dto.ChallengeRequest;
import com.lifekit.backend.auth.dto.VerifyRequest;
import com.lifekit.backend.auth.entity.VerificationPurpose;
import com.lifekit.backend.auth.repository.PhoneVerificationRepository;
import java.time.Clock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class LocalVerificationModeTest {

    private PhoneVerificationRepository repository;
    private VerificationSmsSender smsSender;
    private MockEnvironment environment;
    private PhoneVerificationService service;

    @BeforeEach
    void setUp() {
        repository = mock(PhoneVerificationRepository.class);
        smsSender = mock(VerificationSmsSender.class);

        environment = new MockEnvironment();

        environment.setActiveProfiles("local");

        environment.setProperty("server.address", "127.0.0.1");
        environment.setProperty("AUTH_LOCAL_TEST_ENABLED", "true");
        environment.setProperty("AUTH_LOCAL_TEST_PHONE", "01000000003");
        environment.setProperty("AUTH_LOCAL_TEST_CODE", "123456");

        service = new PhoneVerificationService(
                repository,
                environment,
                smsSender,
                "test-only-secret-for-phone-verification",
                Clock.systemUTC());
    }

    @Test
    void productionProfileCannotIssueTestCode() {
        environment.setActiveProfiles("prod");

        assertRequestRejected("01000000003");
    }

    @Test
    void mixedProfilesCannotIssueTestCode() {
        environment.setActiveProfiles("local", "prod");

        assertRequestRejected("01000000003");
    }

    @Test
    void externalAddressCannotIssueTestCode() {
        environment.setProperty("server.address", "0.0.0.0");

        assertRequestRejected("01000000003");
    }

    @Test
    void invalidTestCodeIsRejected() {
        environment.setProperty("AUTH_LOCAL_TEST_CODE", "123");

        assertRequestRejected("01000000003");
    }

    @Test
    void unregisteredTestPhoneIsRejected() {
        assertRequestRejected("01000000004");
    }

    @Test
    void productionProfileCannotVerifyCode() {
        environment.setActiveProfiles("prod");

        assertThatThrownBy(() -> service.verifyCode(
                new VerifyRequest("test-challenge", "123456")))
                .isInstanceOf(AuthException.class);

        verifyNoInteractions(repository, smsSender);
    }

    private void assertRequestRejected(String phone) {
        assertThatThrownBy(() -> service.sendCode(
                new ChallengeRequest(phone, VerificationPurpose.SIGNUP)))
                .isInstanceOf(AuthException.class);

        verifyNoInteractions(repository, smsSender);
    }
}
