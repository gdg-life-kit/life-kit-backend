package com.lifekit.backend.expiry.service;

/**
 * #27의 알림 저장 어댑터가 구현한다. 호출자와 같은 트랜잭션에서 EXPIRING_SOON을
 * 이벤트 키로 중복 없이 저장하고, 저장 실패 시 예외를 전파해야 한다.
 */
@FunctionalInterface
public interface ExpiryReminderWriter {
    void saveOnce(String eventKey, long ownerId, long taskTemplateId, String message);
}
