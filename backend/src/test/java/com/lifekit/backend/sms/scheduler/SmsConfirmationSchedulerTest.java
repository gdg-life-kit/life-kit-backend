package com.lifekit.backend.sms.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.lifekit.backend.sms.sender.SmsReceiptLookup;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsMessageService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;

class SmsConfirmationSchedulerTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(SmsConfirmationScheduler.class);

    @Test
    void dispatchFlagAloneDoesNotActivateLookups() {
        context.withPropertyValues("lifekit.sms.enabled=true")
                .run(app -> assertThat(app).doesNotHaveBean(SmsConfirmationScheduler.class));
    }

    @Test
    void confirmationRequiresAnExplicitLookupProvider() {
        context.withBean(SmsMessageService.class, () -> mock(SmsMessageService.class))
                .withPropertyValues("lifekit.sms.confirmation-enabled=true")
                .run(app -> assertThat(app).hasFailed());
    }

    @Test
    void schedulesLookupsWithoutEnablingSendsAndAdvancesPastErrors() {
        var timer = mock(TaskScheduler.class);
        var service = mock(SmsMessageService.class);
        var lookup = mock(SmsReceiptLookup.class);
        var first = new SmsSender.Attempt(1, 1);
        var next = new SmsSender.Attempt(2, 2);
        when(service.confirmationCandidates(0, 1)).thenReturn(List.of(first));
        when(service.confirmationCandidates(1, 1)).thenReturn(List.of(next));
        when(service.confirm(first, lookup)).thenThrow(new IllegalStateException());
        context.withBean(TaskScheduler.class, () -> timer)
                .withBean(SmsMessageService.class, () -> service)
                .withBean(SmsReceiptLookup.class, () -> lookup)
                .withPropertyValues("lifekit.sms.confirmation-enabled=true",
                        "lifekit.sms.confirmation-batch-size=1", "lifekit.sms.confirmation-delay=17s")
                .run(app -> {
                    assertThat(app).hasSingleBean(SmsConfirmationScheduler.class).doesNotHaveBean(SmsSender.class);
                    var task = ArgumentCaptor.forClass(Runnable.class);
                    verify(timer).scheduleWithFixedDelay(task.capture(), any(Instant.class), eq(Duration.ofSeconds(17)));
                    task.getValue().run();
                    task.getValue().run();
                    task.getValue().run();
                    verify(service, times(2)).confirm(first, lookup);
                    verify(service).confirm(next, lookup);
                    verify(service).confirmationCandidates(2, 1);
                });
    }
}
