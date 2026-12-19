package com.lifekit.backend.expiry.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.lifekit.backend.expiry.service.ShareExpiryPolicy;
import com.lifekit.backend.expiry.service.ShareExpiryService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.support.SimpleTriggerContext;

class ShareExpirySchedulerTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(ShareExpiryService.class, ShareExpiryScheduler.class);

    @Test
    void disabledByDefaultWithoutDatabaseProcessor() {
        context.run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(ShareExpiryScheduler.class));
    }

    @Test
    void invokesOnlyTheRequestedJobWithFreshPolicy() {
        var service = mock(ShareExpiryService.class);
        var processor = mock(ShareExpiryProcessor.class);
        var first = mock(ShareExpiryPolicy.class);
        var second = mock(ShareExpiryPolicy.class);
        when(service.currentPolicy()).thenReturn(first, second);
        var scheduler = new ShareExpiryScheduler(service, processor);
        scheduler.expireTasks();
        scheduler.notifyOwners();
        verify(processor).expireTasks(first);
        verify(processor).notifyOwners(second);
        verifyNoMoreInteractions(processor);
    }

    @Test
    void registersEveryMinuteAndStartsRemindersAtNineInKorea() {
        // 한국 시간 08:58:30부터 두 작업의 다음 실행 시각을 실제 대기 없이 확인한다.
        var clock = Clock.fixed(Instant.parse("2027-01-23T23:58:30Z"), ZoneOffset.UTC);
        var scheduler = mock(TaskScheduler.class);
        when(scheduler.getClock()).thenReturn(clock);
        context.withPropertyValues("lifekit.expiry.enabled=true")
                .withBean(ShareExpiryProcessor.class, () -> mock(ShareExpiryProcessor.class))
                .withBean(TaskScheduler.class, () -> scheduler)
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed().hasSingleBean(ShareExpiryScheduler.class);
                    var triggers = ArgumentCaptor.forClass(Trigger.class);
                    verify(scheduler, times(2)).schedule(any(Runnable.class), triggers.capture());
                    var late = Clock.fixed(Instant.parse("2027-01-24T11:25:30Z"), ZoneOffset.UTC);
                    assertThat(triggers.getAllValues())
                            .extracting(trigger -> trigger.nextExecution(new SimpleTriggerContext(late)))
                            .containsOnly(Instant.parse("2027-01-24T11:26:00Z"));
                    assertThat(triggers.getAllValues())
                            .extracting(trigger -> trigger.nextExecution(new SimpleTriggerContext(clock)))
                            .containsExactlyInAnyOrder(Instant.parse("2027-01-23T23:59:00Z"),
                                    Instant.parse("2027-01-24T00:00:00Z"));
                });
    }
}
