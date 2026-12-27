package com.lifekit.backend.sms.sender;

import com.lifekit.backend.sms.repository.SmsMessageRepository;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.stereotype.Component;

@Component
@Conditional(LocalSmsSender.IsolatedProfile.class)
public class LocalSmsSender implements SmsSender {

    private final TaskRequestSmsComposer composer;

    private final SmsMessageRepository messages;

    public LocalSmsSender(TaskRequestSmsComposer composer, SmsMessageRepository messages) {
        this.messages = messages;
        this.composer = composer;
    }

    static class IsolatedProfile implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            var profiles = context.getEnvironment().getActiveProfiles();
            return profiles.length == 1 && ("local".equals(profiles[0]) || "test".equals(profiles[0]));
        }
    }

    @Override
    public Result sendTaskRequest(Attempt attempt, long handoverTaskId, String phone, IssuedToken token) {
        // 실제 발송과 같은 본문을 생성하되, 외부 호출이나 원문 보관 없이 접수만 모의한다.
        composer.compose(messages.findOwnerName(handoverTaskId).orElseThrow(), token);
        return new Accepted("local-" + attempt.providerKey());
    }
}
