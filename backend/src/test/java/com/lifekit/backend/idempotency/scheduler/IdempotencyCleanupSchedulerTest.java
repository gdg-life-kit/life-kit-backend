package com.lifekit.backend.idempotency.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.lifekit.backend.idempotency.service.IdempotencyCleanupService;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;

class IdempotencyCleanupSchedulerTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(IdempotencyCleanupScheduler.class);

    @Test
    void disabledByDefault() {
        context.run(app -> assertThat(app).doesNotHaveBean(IdempotencyCleanupScheduler.class));
    }

    @Test
    void schedulesOneBatchPerDelay() {
        var timer = mock(TaskScheduler.class);
        var cleanup = mock(IdempotencyCleanupService.class);
        context.withBean(TaskScheduler.class, () -> timer)
                .withBean(IdempotencyCleanupService.class, () -> cleanup)
                .withPropertyValues("lifekit.idempotency.cleanup-enabled=true",
                        "lifekit.idempotency.cleanup-delay=5m")
                .run(app -> {
                    assertThat(app).hasSingleBean(IdempotencyCleanupScheduler.class);
                    var task = ArgumentCaptor.forClass(Runnable.class);
                    verify(timer).scheduleWithFixedDelay(task.capture(), any(Instant.class), eq(Duration.ofMinutes(5)));
                    task.getValue().run();
                    verify(cleanup).deleteExpiredBatch();
                });
    }
}
