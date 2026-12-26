package com.lifekit.backend.sms.sender;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.lifekit.backend.auth.service.VerificationSmsSender;
import com.lifekit.backend.sms.repository.SmsMessageRepository;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class SolapiConfigurationTest {

    private ApplicationContextRunner context(boolean dispatch, boolean lookup, String... profiles) {
        return new ApplicationContextRunner()
                .withInitializer(ctx -> {
                    ctx.getEnvironment().setActiveProfiles(profiles);
                    ctx.getEnvironment().getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                            "smsTest", Map.of("LIFEKIT_SMS_ENABLED", String.valueOf(dispatch),
                                    "LIFEKIT_SMS_CONFIRMATION_ENABLED", String.valueOf(lookup))));
                })
                .withUserConfiguration(SolapiConfiguration.class, LocalSmsSender.class)
                .withBean(SmsMessageRepository.class, () -> mock(SmsMessageRepository.class))
                .withBean(TaskRequestSmsComposer.class, () -> new TaskRequestSmsComposer("https://front.example"))
                .withPropertyValues("SOLAPI_API_KEY=fixture", "SOLAPI_API_SECRET=fixture",
                        "SOLAPI_SENDER_NUMBER=01000000000", "SOLAPI_ALLOWED_RECIPIENTS=");
    }

    @Test
    void disabledNeedsNoCredentials() {
        context(false, false, "solapi").withPropertyValues("SOLAPI_API_SECRET=")
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(SolapiClient.class)
                        .doesNotHaveBean(SmsSender.class).doesNotHaveBean(SmsReceiptLookup.class));
    }

    @Test
    void verificationRequiresExplicitOptInAndClient() {
        context(true, true, "solapi").run(ctx -> assertThat(ctx).doesNotHaveBean(VerificationSmsSender.class));
        context(false, false, "solapi").withPropertyValues("lifekit.sms.otp-enabled=true")
                .run(ctx -> assertThat(ctx).hasFailed());
        context(false, true, "solapi").withPropertyValues("lifekit.sms.otp-enabled=true")
                .run(ctx -> assertThat(ctx).hasSingleBean(VerificationSmsSender.Live.class)
                        .doesNotHaveBean(SmsSender.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "test"})
    void verificationCannotRunInIsolatedProfile(String profile) {
        context(false, true, "solapi", profile).withPropertyValues("lifekit.sms.otp-enabled=true")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(VerificationSmsSender.class));
    }

    @Test
    void confirmationCanRunWithoutDispatch() {
        context(false, true, "solapi").run(ctx -> assertThat(ctx).hasSingleBean(SmsReceiptLookup.class)
                .doesNotHaveBean(SmsSender.class));
    }

    @Test
    void requiresConfirmationBeforeSending() {
        context(true, false, "solapi").run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    void selectsRealAdapterOnlyWhenEnabled() {
        context(true, true, "solapi").withPropertyValues("SOLAPI_ALLOWED_RECIPIENTS=01000000000, 01000000001")
                .run(ctx -> assertThat(ctx).hasSingleBean(SmsReceiptLookup.class).hasSingleBean(SmsSender.class)
                        .getBean(SmsSender.class).isInstanceOf(SolapiSmsSender.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "test"})
    void isolatedProfilesCannotActivateRealAdapter(String profile) {
        context(true, true, profile).run(ctx -> assertThat(ctx).doesNotHaveBean(SolapiClient.class)
                .getBean(SmsSender.class).isInstanceOf(LocalSmsSender.class));
        context(true, true, "solapi", profile).run(ctx -> assertThat(ctx).doesNotHaveBean(SolapiClient.class)
                .doesNotHaveBean(SmsSender.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SOLAPI_API_KEY=", "SOLAPI_API_SECRET=", "SOLAPI_SENDER_NUMBER=",
            "SOLAPI_ALLOWED_RECIPIENTS=*", "SOLAPI_ALLOWED_RECIPIENTS=01000000000,"})
    void invalidSettingsFailAtStartup(String property) {
        context(true, true, "solapi").withPropertyValues(property)
                .run(ctx -> assertThat(ctx).hasFailed().getFailure().hasRootCauseInstanceOf(IllegalArgumentException.class));
    }
}
