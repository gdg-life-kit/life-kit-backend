package com.lifekit.backend.sms.sender;

import com.lifekit.backend.sms.entity.SmsMessage.Failure;
import com.lifekit.backend.sms.repository.SmsMessageRepository;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

final class SolapiSmsSender implements SmsSender {

    private final SolapiClient client;
    private final SmsMessageRepository messages;
    private final TaskRequestSmsComposer composer;
    private final String from;
    private final Set<String> recipients;

    SolapiSmsSender(SolapiClient client, SmsMessageRepository messages, TaskRequestSmsComposer composer,
                    String from, String allowlist) {
        this.client = client;
        this.messages = messages;
        this.composer = composer;
        this.from = from;
        this.recipients = allowedRecipients(from, allowlist);
    }

    static Set<String> allowedRecipients(String from, String allowlist) {
        // 시연용 기본값은 본인 수신만 허용한다. 빈 항목이나 와일드카드는 허용하지 않는다.
        var recipients = allowlist.isBlank() ? Set.of(from) : Arrays.stream(allowlist.split(",", -1))
                .map(String::strip).collect(Collectors.toUnmodifiableSet());
        if (!from.matches("010[0-9]{8}") || recipients.stream().anyMatch(n -> !n.matches("010[0-9]{8}"))) {
            throw new IllegalArgumentException("SOLAPI 발신번호와 허용 목록에는 국내 휴대전화 번호를 숫자로 지정하세요.");
        }
        return recipients;
    }

    @Override
    public Result sendTaskRequest(Attempt attempt, long taskId, String phone, IssuedToken token) {
        if (!recipients.contains(phone)) {
            return new Rejected(Failure.PERMANENT);
        }
        var message = messages.findById(attempt.messageId()).orElseThrow();
        if (message.getHandoverTaskId() != taskId || !phone.equals(message.getRecipientPhoneNumber())
                || !message.awaitingResult(attempt.number())) {
            return new Rejected(Failure.UNKNOWN);
        }
        return client.send(attempt, message, from, composer.compose(messages.findOwnerName(taskId).orElseThrow(), token).forDelivery());
    }
}
