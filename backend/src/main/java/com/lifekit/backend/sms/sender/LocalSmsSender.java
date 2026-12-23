package com.lifekit.backend.sms.sender;

import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.stereotype.Component;

@Component
@Conditional(LocalSmsSender.IsolatedProfile.class)
public class LocalSmsSender implements SmsSender {

    static class IsolatedProfile implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            var profiles = context.getEnvironment().getActiveProfiles();
            return profiles.length == 1 && ("local".equals(profiles[0]) || "test".equals(profiles[0]));
        }
    }

    @Override
    public Result sendTaskRequest(Attempt attempt, long handoverTaskId, String phone, IssuedToken token) {
        // 외부 호출 없이 접수 ID만 반환한다. 수신 번호나 문자 본문은 출력하지 않는다.
        return new Accepted("local-" + attempt.providerKey());
    }
}
