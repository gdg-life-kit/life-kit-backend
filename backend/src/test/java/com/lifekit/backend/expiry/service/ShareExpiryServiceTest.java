package com.lifekit.backend.expiry.service;

import static com.lifekit.backend.expiry.service.ShareExpiryService.toShareUntilUtc;
import static org.assertj.core.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ShareExpiryServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 1, 24);
    private static final LocalDateTime MIDNIGHT = LocalDateTime.of(2027, 1, 24, 15, 0);
    private final ShareExpiryPolicy policy = at("2027-01-24T00:00:00Z", 7);

    @Test
    void lateRegistrationAndRestartUseActualRemainingDays() {
        var late = at("2027-01-24T14:59:00Z", 7);
        assertThat(late.shouldNotify(MIDNIGHT, null, false, true)).isTrue();
        assertThat(late.shouldNotify(MIDNIGHT, late.nowUtc(), false, true)).isFalse();
        assertThat(late.reminderMessage(MIDNIGHT)).contains("오늘");
        assertThat(late.reminderMessage(MIDNIGHT.plusDays(2))).contains("2일");
    }

    private ShareExpiryPolicy at(String instant, int days) {
        return new ShareExpiryService(Clock.fixed(Instant.parse(instant), ZoneOffset.UTC), days).currentPolicy();
    }

    @Test
    void lastDayIncludesKoreanEveningAndEndsAtNextMidnight() {
        assertThat(toShareUntilUtc(TODAY)).isEqualTo(MIDNIGHT);
        var before = at("2027-01-24T14:59:59.999999Z", 7);
        var exact = at("2027-01-24T15:00:00Z", 7);
        var after = at("2027-01-24T15:00:00.000001Z", 7);
        assertThat(before.isWithinDeadline(MIDNIGHT)).isTrue();
        assertThat(before.isExpired(MIDNIGHT)).isFalse();
        assertThat(exact.isWithinDeadline(MIDNIGHT)).isFalse();
        assertThat(exact.isExpired(MIDNIGHT)).isTrue();
        assertThat(after.isExpired(MIDNIGHT)).isTrue();
        assertThat(exact.shouldNotify(MIDNIGHT, null, false, true)).isFalse();
    }

    @Test
    void unsetDeadlineIsNeitherExecutableNorExpired() {
        assertThat(toShareUntilUtc(null)).isNull();
        assertThat(policy.isWithinDeadline(null)).isFalse();
        assertThat(policy.isExpired(null)).isFalse();
        assertThat(policy.shouldRevokeAccess(null, null)).isFalse();
        assertThat(policy.shouldNotify(null, null, false, true)).isFalse();
    }

    @Test
    void catchesUpOverdueTasksWithoutRevokingOthersOrRepeatingRevocation() {
        var overdue = toShareUntilUtc(TODAY.minusDays(3));
        assertThat(policy.shouldRevokeAccess(overdue, null)).isTrue();
        assertThat(policy.shouldRevokeAccess(overdue, policy.nowUtc())).isFalse();
        assertThat(policy.shouldRevokeAccess(MIDNIGHT, null)).isFalse();
        assertThat(policy.shouldNotify(overdue, null, false, true)).isFalse();
    }

    @Test
    void includesNewTasksInsideWindowThroughLastDay() {
        assertThat(policy.shouldNotify(toShareUntilUtc(TODAY.plusDays(8)), null, false, true)).isFalse();
        for (int days : new int[]{7, 6, 1, 0}) {
            assertThat(policy.shouldNotify(toShareUntilUtc(TODAY.plusDays(days)), null, false, true)).isTrue();
        }
    }

    @Test
    void usesKoreanCalendarDateAcrossLeapDayEvenWithUtcClock() {
        var feb29 = at("2028-02-28T15:00:00Z", 1);
        assertThat(feb29.reminderLimitUtc()).isEqualTo(LocalDateTime.of(2028, 3, 1, 15, 0));
        assertThat(feb29.shouldNotify(toShareUntilUtc(LocalDate.of(2028, 3, 1)), null, false, true)).isTrue();
    }

    @Test
    void excludesDeletedDisabledAndAlreadyNotifiedSettings() {
        assertThat(policy.shouldNotify(MIDNIGHT, null, true, true)).isFalse();
        assertThat(policy.shouldNotify(MIDNIGHT, null, false, false)).isFalse();
        assertThat(policy.shouldNotify(MIDNIGHT, policy.nowUtc(), false, true)).isFalse();
        // 기한을 변경한 업무는 저장소에서 알림 시각을 초기화한 뒤 다시 판정한다.
        assertThat(policy.shouldNotify(toShareUntilUtc(TODAY.plusDays(2)), null, false, true)).isTrue();
    }

    @Test
    void allowsSameDayOnlyAndRejectsNegativeWindow() {
        var sameDay = at("2027-01-24T00:00:00Z", 0);
        assertThat(sameDay.shouldNotify(MIDNIGHT, null, false, true)).isTrue();
        assertThat(sameDay.shouldNotify(MIDNIGHT.plusDays(1), null, false, true)).isFalse();
        assertThatIllegalArgumentException().isThrownBy(() -> new ShareExpiryService(-1));
    }
}
