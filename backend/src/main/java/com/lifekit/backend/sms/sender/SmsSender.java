package com.lifekit.backend.sms.sender;

import com.lifekit.backend.sms.entity.SmsMessage.Failure;
import java.util.Objects;

@FunctionalInterface
public interface SmsSender {

    // #29 연동 시 발송 직전에 업무 접근 권한을 확인하고 링크를 생성한다.
    // 대기열에는 링크 원문을 남기지 않는다.
    // 동일 시도의 접수 조회에는 같은 키를 쓰고, 확정 실패 후 재시도에만 번호를 증가시킨다.
    record Attempt(long messageId, int number) {
        public String providerKey() {
            return messageId + "-" + number;
        }
    }

    Result sendTaskRequest(Attempt attempt, long handoverTaskId, String phone);

    sealed interface Result permits Accepted, Rejected {}

    record Accepted(String providerMessageId) implements Result {
        public Accepted {
            if (providerMessageId == null || providerMessageId.isBlank() || providerMessageId.length() > 100) {
                throw new IllegalArgumentException("발송 접수 ID가 올바르지 않습니다.");
            }
        }
    }

    record Rejected(Failure reason) implements Result {
        public Rejected {
            Objects.requireNonNull(reason);
        }
    }
}
