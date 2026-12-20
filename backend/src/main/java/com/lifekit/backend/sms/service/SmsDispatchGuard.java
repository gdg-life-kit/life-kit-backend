package com.lifekit.backend.sms.service;

import com.lifekit.backend.sms.entity.SmsMessage.StopReason;
import com.lifekit.backend.sms.sender.SmsSender;
import java.util.Optional;

@FunctionalInterface
public interface SmsDispatchGuard {

    // 빈 결과만 발송 가능하다. 조회 장애는 허용으로 간주하지 않고 다음 검사로 미룬다.
    Optional<StopReason> stopReason(SmsSender.Attempt attempt);
}
