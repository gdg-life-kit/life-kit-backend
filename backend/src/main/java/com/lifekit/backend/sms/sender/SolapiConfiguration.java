package com.lifekit.backend.sms.sender;

import com.lifekit.backend.sms.repository.SmsMessageRepository;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("solapi & !local & !test")
public class SolapiConfiguration {

    // 업무 링크 발송과 별도로 명시적으로 허용한 시연 번호에만 인증번호를 발송한다.
    @Bean
    @org.springframework.context.annotation.Primary
    @ConditionalOnProperty(name = "lifekit.sms.otp-enabled", havingValue = "true")
    com.lifekit.backend.auth.service.VerificationSmsSender verificationSender(
            SolapiClient client, @Value("${SOLAPI_SENDER_NUMBER:}") String from,
            @Value("${SOLAPI_ALLOWED_RECIPIENTS:}") String allowed) {
        var recipients = allowed.isBlank() ? java.util.Set.of(from)
                : java.util.Arrays.stream(allowed.split(",", -1)).map(String::strip)
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (!from.matches("010[0-9]{8}") || recipients.stream().anyMatch(n -> !n.matches("010[0-9]{8}"))) {
            throw new IllegalArgumentException("인증 문자 발신번호와 수신 허용 목록을 확인하세요.");
        }
        return new com.lifekit.backend.auth.service.VerificationSmsSender.Live() {

            public void sendCode(String phone, String code) {
                if (!recipients.contains(phone) || !code.matches("[0-9]{6}") ||
                        !client.sendVerification(from, phone, code)) {
                    throw new com.lifekit.backend.auth.service.AuthException(
                            503, "SMS_UNAVAILABLE", "인증번호를 발송할 수 없습니다.");
                }
            }
        };
    }

    // 실발송에는 접수 확인이 필수다. 발송만 끄면 미확정 건의 조회는 계속할 수 있다.
    @Bean
    @ConditionalOnProperty(name = "lifekit.sms.confirmation-enabled", havingValue = "true")
    SolapiClient solapiClient(@Value("${SOLAPI_API_KEY:}") String key,
                              @Value("${SOLAPI_API_SECRET:}") String secret) {
        return new SolapiClient(URI.create("https://api.solapi.com"), key, secret, Duration.ofSeconds(8));
    }

    @Bean
    @ConditionalOnProperty(name = "lifekit.sms.confirmation-enabled", havingValue = "true")
    SmsReceiptLookup solapiLookup(SolapiClient client, SmsMessageRepository messages) {
        return attempt -> client.lookup(attempt, messages.findById(attempt.messageId()).orElseThrow());
    }

    @Bean
    @ConditionalOnProperty(name = "lifekit.sms.enabled", havingValue = "true")
    SmsSender solapiSender(SolapiClient client, SmsMessageRepository messages, TaskRequestSmsComposer composer,
                           @Value("${SOLAPI_SENDER_NUMBER:}") String from,
                           @Value("${SOLAPI_ALLOWED_RECIPIENTS:}") String allowed) {
        return new SolapiSmsSender(client, messages, composer, from, allowed);
    }
}
