package com.lifekit.backend.sms.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.service.SmsMessageService;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;

class SmsDispatchSchedulerTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(SmsDispatchScheduler.class);

    @Test
    void disabledByDefaultEvenWithoutSender() {
        context.run(app -> assertThat(app).doesNotHaveBean(SmsDispatchScheduler.class));
    }

    @Test
    void schedulesWithConfiguredDelayAndBatchSize() {
        var timer = mock(TaskScheduler.class);
        var service = mock(SmsMessageService.class);
        context.withBean(TaskScheduler.class, () -> timer)
                .withBean(SmsMessageService.class, () -> service)
                .withBean(SmsSender.class, () -> mock(SmsSender.class))
                .withPropertyValues("lifekit.sms.enabled=true", "lifekit.sms.batch-size=3",
                        "lifekit.sms.dispatch-delay=7s")
                .run(app -> {
                    assertThat(app).hasSingleBean(SmsDispatchScheduler.class);
                    var task = ArgumentCaptor.forClass(Runnable.class);
                    verify(timer).scheduleWithFixedDelay(task.capture(), any(Instant.class), eq(Duration.ofSeconds(7)));
                    task.getValue().run();
                    verify(service).dueIds(3);
                });
    }
}
