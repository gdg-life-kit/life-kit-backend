package com.lifekit.backend.expiry.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ShareExpiryService {

    public static final String KOREA = "Asia/Seoul";
    private static final ZoneId SEOUL = ZoneId.of(KOREA);

    private final Clock clock;
    private final int reminderDays;

    @Autowired
    public ShareExpiryService(@Value("${lifekit.expiry.reminder-days:7}") int reminderDays) {
        this(Clock.systemUTC(), reminderDays);
    }

    ShareExpiryService(Clock clock, int reminderDays) {
        if (reminderDays < 0) {
            throw new IllegalArgumentException("만료 예고 기간은 0일 이상이어야 합니다.");
        }
        this.clock = Objects.requireNonNull(clock);
        this.reminderDays = reminderDays;
    }

    // shareEndDate는 마지막 열람 가능일이다. DB에는 접근이 차단되는 첫 순간을 UTC로 저장한다.
    public static LocalDateTime toShareUntilUtc(LocalDate shareEndDate) {
        if (shareEndDate == null) {
            return null;
        }
        return shareEndDate.plusDays(1).atStartOfDay(SEOUL)
                .withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    // 한 번의 판정에서 자정을 사이에 두고 현재 시각과 예고 기준일이 달라지지 않도록 한다.
    public ShareExpiryPolicy currentPolicy() {
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        LocalDate today = now.atZone(SEOUL).toLocalDate();
        return new ShareExpiryPolicy(LocalDateTime.ofInstant(now, ZoneOffset.UTC),
                toShareUntilUtc(today.plusDays(reminderDays)));
    }
}
