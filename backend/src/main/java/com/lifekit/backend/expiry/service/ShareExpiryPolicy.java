package com.lifekit.backend.expiry.service;

import java.time.LocalDateTime;

/**
 * 시각은 모두 UTC다. 요청 처리 시에는 스케줄러와 무관하게 현재 정책을 다시 얻어 검사한다.
 * 이 판정은 기한만 다루며, 실제 권한과 인계 상태는 호출하는 도메인에서 검증한다.
 */
public record ShareExpiryPolicy(LocalDateTime nowUtc, LocalDateTime reminderLimitUtc) {

    public boolean isWithinDeadline(LocalDateTime shareUntilUtc) {
        return shareUntilUtc != null && nowUtc.isBefore(shareUntilUtc);
    }

    public boolean isExpired(LocalDateTime shareUntilUtc) {
        // 기한 미설정은 신규 실행 대상에서 제외하되 만료 처리할 업무로 간주하지 않는다.
        return shareUntilUtc != null && !nowUtc.isBefore(shareUntilUtc);
    }

    public boolean shouldRevokeAccess(LocalDateTime shareUntilUtc, LocalDateTime accessRevokedAt) {
        // 완료·거절 업무도 열람 권한은 회수한다. 응답 상태 보존은 HandoverTask.expire에 맡긴다.
        return accessRevokedAt == null && isExpired(shareUntilUtc);
    }

    public boolean shouldNotify(LocalDateTime shareUntilUtc, LocalDateTime expiryNotifiedAt,
                                boolean deleted, boolean expiryEnabled) {
        // 정확히 D-7인 날만 비교하면 신규 등록이나 지연 실행으로 예고가 누락된다.
        return expiryEnabled && !deleted && expiryNotifiedAt == null
                && isWithinDeadline(shareUntilUtc) && !shareUntilUtc.isAfter(reminderLimitUtc);
    }
}
