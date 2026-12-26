package com.lifekit.backend.expiry.service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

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
        // 완료·거절 업무도 열람 권한은 회수한다. 응답 상태는 #21의 HandoverTask.expire 규칙에 따라 보존한다.
        return accessRevokedAt == null && isExpired(shareUntilUtc);
    }

    // 종료 시각은 마지막 공유일 다음 날 0시다. 남은 시간 대신 한국 날짜 차이를 사용한다.
    public String reminderMessage(LocalDateTime shareUntilUtc) {
        if (!isWithinDeadline(shareUntilUtc)) {
            throw new IllegalArgumentException("유효한 공유 기한이 필요합니다.");
        }
        var zone = ZoneId.of(ShareExpiryService.KOREA);
        var today = nowUtc.atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDate();
        var lastDay = shareUntilUtc.minusNanos(1).atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDate();
        long days = ChronoUnit.DAYS.between(today, lastDay);
        return days == 0 ? "오늘 업무 공유가 종료됩니다." : "업무 공유 종료까지 " + days + "일 남았습니다.";
    }

    public boolean shouldNotify(LocalDateTime shareUntilUtc, LocalDateTime expiryNotifiedAt,
                                boolean deleted, boolean expiryEnabled) {
        // 정확히 D-7인 날만 비교하면 신규 등록이나 지연 실행으로 예고가 누락된다.
        return expiryEnabled && !deleted && expiryNotifiedAt == null
                && isWithinDeadline(shareUntilUtc) && !shareUntilUtc.isAfter(reminderLimitUtc);
    }
}
