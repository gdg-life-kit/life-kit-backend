package com.lifekit.backend.work.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.work.dto.WorkResponse;
import com.lifekit.backend.work.dto.WorkResponse.Entry;
import com.lifekit.backend.work.dto.WorkResponse.SharedField;
import com.lifekit.backend.work.dto.WorkResponse.Type;
import com.lifekit.backend.work.repository.TaskWorkRepository;
import com.lifekit.backend.work.repository.TaskWorkRepository.Snapshot;
import com.lifekit.backend.work.repository.TaskWorkRepository.Target;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.function.LongFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

class TaskWorkServiceTest {

    private static final LocalDateTime END = LocalDateTime.of(2027, 1, 24, 15, 0);
    private final TaskWorkRepository repository = mock(TaskWorkRepository.class);
    private final Clock clock = mock(Clock.class);
    private final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
    private final TaskWorkService service = new TaskWorkService(repository, beans.getBeanProvider(WorkAccess.class),
            beans.getBeanProvider(SnapshotDecryptor.class), beans.getBeanProvider(Clock.class));

    private void prepare(LocalDateTime share, LocalDateTime token, Runnable commit) {
        beans.registerSingleton("clock", clock);
        beans.registerSingleton("access", new WorkAccess() {
            @Override
            public <T> T readSharedInfo(long tokenId, LongFunction<T> reader) {
                T response = reader.apply(7);
                commit.run();
                return response;
            }
        });
        when(clock.instant()).thenReturn(END.minusNanos(1000).toInstant(ZoneOffset.UTC));
        when(repository.lockTarget(31, 7)).thenReturn(Optional.of(
                new Target("task_a", "업무", "IN_PROGRESS", share, token)));
    }

    @Test
    void unknownStatusIsDeniedBeforeSnapshotRead() {
        prepare(END, END, () -> {});
        when(repository.lockTarget(31, 7)).thenReturn(Optional.of(
                new Target("task_a", "업무", "UNKNOWN", END, END)));
        var decryptor = mock(SnapshotDecryptor.class);
        beans.registerSingleton("decryptor", decryptor);
        assertThatThrownBy(() -> service.read(31)).isInstanceOf(WorkException.class).hasMessage("REQUEST_FORBIDDEN");
        verify(repository, never()).snapshots(7);
        verifyNoInteractions(decryptor);
    }

    @ParameterizedTest
    @CsvSource({"0,1", "1,0", "0,0"})
    void blocksAtEarlierDeadline(int shareHours, int tokenHours) {
        var share = END.plusHours(shareHours);
        prepare(share, END.plusHours(tokenHours), () -> {});
        beans.registerSingleton("decryptor", mock(SnapshotDecryptor.class));
        assertThat(service.read(31).expiresAt().toInstant()).isEqualTo(END.toInstant(ZoneOffset.UTC));
        when(clock.instant()).thenReturn(END.toInstant(ZoneOffset.UTC), END.plusNanos(1000).toInstant(ZoneOffset.UTC));
        assertThatThrownBy(() -> service.read(31)).hasMessage("ACCESS_ENDED");
        assertThatThrownBy(() -> service.read(31)).hasMessage("ACCESS_ENDED");
        verify(repository, times(1)).snapshots(7);
    }

    @Test
    void blocksIfCommitWaitCrossesDeadline() {
        prepare(END, END, () -> when(clock.instant()).thenReturn(END.toInstant(ZoneOffset.UTC)));
        beans.registerSingleton("decryptor", mock(SnapshotDecryptor.class));
        assertThatThrownBy(() -> service.read(31)).hasMessage("ACCESS_ENDED");
    }

    @Test
    void failedAccessLogCommitDiscardsResponse() {
        prepare(END, END, () -> { throw new IllegalStateException("storage error"); });
        beans.registerSingleton("decryptor", mock(SnapshotDecryptor.class));
        assertThatThrownBy(() -> service.read(31)).hasMessage("INTERNAL_ERROR").hasNoCause();
        verify(repository).records(7);
    }

    @Test
    void requiresAccessLogAndDecryptionBindings() {
        assertThatThrownBy(() -> service.read(0)).hasMessage("INVALID_LINK");
        assertThatThrownBy(() -> service.read(31)).hasMessage("INTERNAL_ERROR");
        verifyNoInteractions(repository);
        prepare(END, END, () -> {});
        assertThatThrownBy(() -> service.read(31)).hasMessage("INTERNAL_ERROR");
        verify(repository, never()).snapshots(anyLong());
    }

    @Test
    void rejectsInvalidFieldsAndDoesNotPrintSensitiveValues() {
        var snapshot = new Snapshot(1, "test-uid", "test-label", "test-value");
        var field = new SharedField("test-label", "test-value");
        var entry = new Entry(Type.NOTE, "test-note", END.atOffset(ZoneOffset.UTC));
        var work = new WorkResponse("test-id", "test-title", WorkResponse.Status.ACCEPTED,
                END.atOffset(ZoneOffset.UTC), List.of(field), List.of(entry));
        assertThat(List.of(snapshot, field, entry, work).toString()).doesNotContain("test-");
        assertThatIllegalArgumentException().isThrownBy(() -> new SharedField("가".repeat(51), "값"));
        assertThatIllegalArgumentException().isThrownBy(() -> new SharedField("항목", "가".repeat(1001)));
        assertThatIllegalArgumentException().isThrownBy(() -> new Entry(Type.NOTE, null, entry.createdAt()));
    }
}
