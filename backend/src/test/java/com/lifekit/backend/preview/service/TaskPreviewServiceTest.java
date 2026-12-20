package com.lifekit.backend.preview.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.preview.repository.TaskPreviewRepository;
import com.lifekit.backend.preview.repository.TaskPreviewRepository.Target;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

class TaskPreviewServiceTest {

    private static final LocalDateTime END = LocalDateTime.of(2027, 1, 24, 15, 0);
    private final TaskPreviewRepository repository = mock(TaskPreviewRepository.class);

    private TaskPreviewService at(LocalDateTime now) {
        var factory = new DefaultListableBeanFactory();
        factory.registerSingleton("clock", Clock.fixed(now.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
        return new TaskPreviewService(repository, factory.getBeanProvider(Clock.class));
    }

    @Test
    void rejectsMissingIdBeforeLookup() {
        assertThatThrownBy(() -> at(END).preview(0)).hasMessage("INVALID_LINK");
        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @CsvSource({"0,1", "1,0", "0,0"})
    void stopsAtFirstDeadline(int shareHours, int tokenHours) {
        var task = new Target("task_a", "소유자", "업무", "COMPLETED",
                END.plusHours(shareHours), END.plusHours(tokenHours));
        when(repository.lockByToken(1)).thenReturn(Optional.of(task));
        assertThat(at(END.minusNanos(1000)).preview(1).expiresAt().toInstant())
                .isEqualTo(task.shareUntil().toInstant(ZoneOffset.UTC));
        assertThatThrownBy(() -> at(END).preview(1)).hasMessage("ACCESS_ENDED");
        assertThatThrownBy(() -> at(END.plusNanos(1000)).preview(1)).hasMessage("ACCESS_ENDED");
    }

    @ParameterizedTest
    @CsvSource({"EXPIRED,ACCESS_ENDED", "REVOKED,ACCESS_ENDED", "UNKNOWN,REQUEST_FORBIDDEN"})
    void blocksUnavailableStatuses(String status, String error) {
        var task = new Target("task_a", "소유자", "업무", status, END, END);
        when(repository.lockByToken(1)).thenReturn(Optional.of(task));
        assertThatThrownBy(() -> at(END.minusHours(1)).preview(1)).hasMessage(error);
    }

    @ParameterizedTest
    @ValueSource(ints = {31, 51})
    void rejectsOversizedFieldsWithoutExposingValues(int length) {
        var task = new Target("task_a", length == 31 ? "가".repeat(length) : "소유자",
                "나".repeat(length), "PENDING", END, END);
        when(repository.lockByToken(1)).thenReturn(Optional.of(task));
        assertThatThrownBy(() -> at(END.minusHours(1)).preview(1)).hasMessage("INTERNAL_ERROR");
    }
}
