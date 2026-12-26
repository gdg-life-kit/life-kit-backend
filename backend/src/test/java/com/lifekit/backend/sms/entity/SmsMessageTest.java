package com.lifekit.backend.sms.entity;

import static com.lifekit.backend.sms.entity.SmsDeliveryStatus.*;
import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;
import static org.assertj.core.api.Assertions.*;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class SmsMessageTest {

    private final LocalDateTime start = LocalDateTime.of(2026, 12, 18, 0, 0);
    private final SmsMessage message = new SmsMessage(1, "dummy-a", start);
    private final List<Duration> delays = List.of(Duration.ofMinutes(1), Duration.ofMinutes(5),
            Duration.ofMinutes(15));

    @Test
    void reservesOnlyTheCurrentAttemptAtDatabasePrecision() {
        message.claim(start);
        message.failed(UNKNOWN, start, delays);
        var timeout = Duration.ofMinutes(10);
        var interval = Duration.ofSeconds(30).plusNanos(1999);
        assertThat(message.claimConfirmation(2, start, timeout, interval)).isFalse();
        assertThat(message.claimConfirmation(1, start, timeout, interval)).isTrue();
        assertThat(message.getNextConfirmationAt()).isEqualTo(start.plusSeconds(30).plusNanos(1000));
        assertThat(message.claimConfirmation(1, start.plusSeconds(30), timeout, interval)).isFalse();
        assertThat(message.getNextRetryAt()).isNull();
    }

    @Test
    void permitsExactlyThreeRetriesAfterInitialFailure() {
        LocalDateTime now = start;
        for (int i = 0; i < delays.size(); i++) {
            assertThat(message.claim(now)).isTrue();
            assertThat(message.getRetryCount()).isEqualTo(i);
            message.failed(TEMPORARY, now, delays);
            now = now.plus(delays.get(i));
            assertThat(message.getStatus()).isEqualTo(QUEUED);
            assertThat(message.getNextRetryAt()).isEqualTo(now);
            assertThat(message.claim(now.minusSeconds(1))).isFalse();
        }
        assertThat(message.claim(now)).isTrue();
        message.failed(TEMPORARY, now, delays);
        assertThat(message.getRetryCount()).isEqualTo(3);
        assertThat(message.getStatus()).isEqualTo(FAILED);
        assertThat(message.claim(now.plusDays(1))).isFalse();
    }

    @Test
    void successOnRetryIsFinal() {
        message.claim(start);
        message.failed(TEMPORARY, start, delays);
        var later = start.plusMinutes(1);
        assertThat(message.claim(later)).isTrue();
        message.sent("local-id", later);
        assertThat(message.getStatus()).isEqualTo(SENT);
        assertThat(message.getSentAt()).isEqualTo(later);
        assertThat(message.getFailureCode()).isNull();
        assertThat(message.claim(later)).isFalse();
        assertThatIllegalStateException().isThrownBy(() -> message.failed(TEMPORARY, later, delays));
    }

    @Test
    void permanentFailureDoesNotRetry() {
        message.claim(start);
        message.failed(PERMANENT, start, delays);
        assertThat(message.getStatus()).isEqualTo(FAILED);
        assertThat(message.getRetryCount()).isZero();
        assertThat(message.claim(start.plusDays(1))).isFalse();
    }

    @Test
    void rejectsInvalidRequestsAndUnclaimedResults() {
        assertThatIllegalArgumentException().isThrownBy(() -> new SmsMessage(0, "dummy", start));
        assertThatIllegalArgumentException().isThrownBy(() -> new SmsMessage(1, " ", start));
        assertThatIllegalStateException().isThrownBy(() -> message.sent("local-id", start));
    }
}
