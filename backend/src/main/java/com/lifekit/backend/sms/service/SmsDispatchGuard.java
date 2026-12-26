package com.lifekit.backend.sms.service;

import com.lifekit.backend.sms.entity.SmsMessage.StopReason;
import com.lifekit.backend.sms.sender.SmsSender;
import java.time.LocalDateTime;

@FunctionalInterface
public interface SmsDispatchGuard {

    sealed interface Decision permits Allowed, Stopped {}
    record Allowed(LocalDateTime shareUntil) implements Decision {}
    record Stopped(StopReason reason) implements Decision {}

    Decision check(SmsSender.Attempt attempt);
}
