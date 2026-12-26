package com.lifekit.backend.progress.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.progress.dto.ProgressRequest;
import com.lifekit.backend.progress.dto.WorkResponse;
import com.lifekit.backend.progress.repository.TaskProgressRepository;
import com.lifekit.backend.progress.repository.TaskProgressRepository.SavedEntry;
import com.lifekit.backend.progress.repository.TaskProgressRepository.Target;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

class TaskProgressServiceTest {

    private final TaskProgressRepository repository = mock(TaskProgressRepository.class);
    private final SharedInfoReader reader = mock(SharedInfoReader.class);
    private final Clock clock = mock(Clock.class);
    private final LocalDateTime end = LocalDateTime.of(2027, 1, 24, 15, 0);
    private final String key = UUID.randomUUID().toString();
    private final ProgressRequest done = new ProgressRequest(ProgressRequest.Type.COMPLETE, null);

    private TaskProgressService service(ProgressIdempotency adapter) {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("clock", clock);
        beans.registerSingleton("reader", reader);
        beans.registerSingleton("keys", adapter);
        return new TaskProgressService(repository, beans.getBeanProvider(ProgressIdempotency.class),
                beans.getBeanProvider(SharedInfoReader.class), beans.getBeanProvider(Clock.class));
    }

    @Test
    void checksAgainBeforeMutationWhenDeadlinePasses() {
        when(repository.lockTarget(7)).thenReturn(Optional.of(new Target(3, "rq_a", "A", "ACCEPTED", end, end)));
        when(clock.instant()).thenReturn(end.minusSeconds(1).toInstant(ZoneOffset.UTC), end.toInstant(ZoneOffset.UTC));
        var service = service((token, uuid, input, access, insert) -> {
            access.run();
            return insert.getAsLong();
        });
        assertThatThrownBy(() -> service.write(7, key, done)).hasMessage("ACCESS_ENDED");
        verify(repository, never()).append(any(), any(), any(), any());
        verifyNoInteractions(reader);
    }

    @ParameterizedTest
    @CsvSource({"0,1", "1,0", "0,0"})
    void replayReturnsFirstDeadlineAndStopsAtThatInstant(int shareHours, int tokenHours) {
        when(repository.lockTarget(7)).thenReturn(Optional.of(new Target(3, "rq_a", "A", "COMPLETED",
                end.plusHours(shareHours), end.plusHours(tokenHours))));
        var entry = new WorkResponse.Entry(done.type(), null, end.minusHours(1).atOffset(ZoneOffset.UTC));
        when(repository.records(3)).thenReturn(List.of(new SavedEntry(9, entry)));
        when(clock.instant()).thenReturn(end.minusNanos(1000).toInstant(ZoneOffset.UTC));
        var service = service((token, uuid, input, access, insert) -> {
            access.run();
            return 9;
        });
        assertThat(service.write(7, key, done).expiresAt().toInstant()).isEqualTo(end.toInstant(ZoneOffset.UTC));
        when(clock.instant()).thenReturn(end.toInstant(ZoneOffset.UTC));
        assertThatThrownBy(() -> service.write(7, key, done)).hasMessage("ACCESS_ENDED");
        verify(reader).read(7, 3);
        verify(repository, never()).append(any(), any(), any(), any());
    }

    @Test
    void refusesReplayIfAccessExpiresDuringSharedInfoRead() {
        when(repository.lockTarget(7)).thenReturn(Optional.of(new Target(3, "rq_a", "A", "COMPLETED", end, end)));
        var entry = new WorkResponse.Entry(done.type(), null, end.minusHours(1).atOffset(ZoneOffset.UTC));
        when(repository.records(3)).thenReturn(List.of(new SavedEntry(9, entry)));
        when(clock.instant()).thenReturn(end.minusSeconds(1).toInstant(ZoneOffset.UTC));
        when(reader.read(7, 3)).thenAnswer(call -> {
            when(clock.instant()).thenReturn(end.toInstant(ZoneOffset.UTC));
            return List.of();
        });
        var service = service((token, uuid, input, access, insert) -> {
            access.run();
            return 9;
        });
        assertThatThrownBy(() -> service.write(7, key, done)).hasMessage("ACCESS_ENDED");
        verify(reader).read(7, 3);
        verify(repository, never()).append(any(), any(), any(), any());
    }
}
