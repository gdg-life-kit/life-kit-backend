package com.lifekit.backend.sms.sender;

import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.auth.service.VerificationSmsSender;
import com.lifekit.backend.sms.repository.SmsMessageRepository;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("solapi & !local & !test")
public class SolapiConfiguration {

    // 업무 예약 발송과 인증번호 발송은 별도 동의로 켠다. 인증번호는 재시도 큐에 넣지 않는다.
    @Bean
    @Primary
    @ConditionalOnProperty(name = "lifekit.sms.otp-enabled", havingValue = "true")
    VerificationSmsSender.Live verificationSender(SolapiClient client,
            @Value("${SOLAPI_SENDER_NUMBER:}") String from,
            @Value("${SOLAPI_ALLOWED_RECIPIENTS:}") String allowed) {
        var recipients = SolapiSmsSender.allowedRecipients(from, allowed);
        return (phone, code) -> {
            if (phone == null || !recipients.contains(phone) || code == null || !code.matches("[0-9]{6}")
                    || !client.sendVerification(from, phone, code)) {
                throw new AuthException(503, "SMS_UNAVAILABLE", "인증번호를 발송할 수 없습니다.");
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
