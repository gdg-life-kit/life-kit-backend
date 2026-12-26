package com.lifekit.backend.sms.sender;

@FunctionalInterface
public interface SmsReceiptLookup {

    // 발송 때 사용한 attempt.providerKey()로 해당 시도만 조회한다. 발송이나 토큰 발급은 하지 않는다.
    // 검색 지연·미조회·시간 초과는 UNKNOWN이다. 미접수가 확정된 경우에만 TEMPORARY/PERMANENT를 반환한다.
    SmsSender.Result lookup(SmsSender.Attempt attempt);
}
