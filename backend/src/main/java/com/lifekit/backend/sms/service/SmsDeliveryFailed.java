package com.lifekit.backend.sms.service;

// #27에서 메시지 ID를 중복 방지 키로 사용한다. 전화번호나 제공자 응답은 전달하지 않는다.
public record SmsDeliveryFailed(long messageId, long handoverTaskId) {}
