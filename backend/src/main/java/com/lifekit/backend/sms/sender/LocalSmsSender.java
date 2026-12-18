package com.lifekit.backend.sms.sender;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile({"local", "test"})
public class LocalSmsSender implements SmsSender {

    @Override
    public Result sendTaskRequest(long messageId, long handoverTaskId, String phone) {
        // 외부 호출 없이 접수 ID만 반환한다. 수신 번호나 문자 본문은 출력하지 않는다.
        return new Accepted("local-" + messageId);
    }
}
