package com.lifekit.backend.handover.end.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.handover.end.repository.HandoverEndRepository;
import com.lifekit.backend.handover.end.repository.HandoverEndRepository.Target;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

class HandoverEndServiceTest {

    private final HandoverEndRepository repository = mock(HandoverEndRepository.class);
    private final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
    private final HandoverEndService service = new HandoverEndService(repository,
            beans.getBeanProvider(EndIdempotency.class), beans.getBeanProvider(EndLinkRevoker.class),
            beans.getBeanProvider(EndSmsStopper.class), beans.getBeanProvider(Clock.class));
    private final String key = UUID.randomUUID().toString();

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"invalid", "1-1-1-1-1", "00000000-0000-0000-0000-00000000000z"})
    void requiresCanonicalUuid(String invalid) {
        assertThatThrownBy(() -> service.end(1, "ho_A", invalid)).hasMessage("INVALID_INPUT").hasNoCause();
        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"ho/a", "ho a", "인계", "ho_A\n"})
    void rejectsInvalidId(String id) {
        assertThatThrownBy(() -> service.end(1, id, key)).hasMessage("INVALID_INPUT");
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsUnauthenticatedCallerAndMissingAdapter() {
        assertThatThrownBy(() -> service.end(0, "ho_A", key)).hasMessage("AUTH_REQUIRED");
        assertThatThrownBy(() -> service.end(1, "a".repeat(65), key)).hasMessage("INVALID_INPUT");
        assertThatThrownBy(() -> service.end(1, "a".repeat(64), key)).hasMessage("INTERNAL_ERROR").hasNoCause();
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsReplayForWrongResultOrActor() {
        beans.registerSingleton("replay", (EndIdempotency) (actor, id, uuid, first, replay) -> replay.apply(7));
        var endedAt = LocalDateTime.of(2027, 1, 1, 0, 0);
        when(repository.lock("ho_A"))
                .thenReturn(Optional.of(new Target(9, 1, 2, 5L, "ENDED", 1L, endedAt)))
                .thenReturn(Optional.of(new Target(7, 1, 2, 5L, "ENDED", 2L, endedAt)));
        assertThatThrownBy(() -> service.end(1, "ho_A", key)).hasMessage("FORBIDDEN");
        assertThatThrownBy(() -> service.end(1, "ho_A", key)).hasMessage("FORBIDDEN");
        verify(repository, never()).lockTasks(anyLong());
    }

    @Test
    void preservesConflictFromIdempotencyAdapter() {
        beans.registerSingleton("conflict", (EndIdempotency) (actor, id, uuid, first, replay) -> {
            throw new HandoverEndException(HandoverEndException.Code.IDEMPOTENCY_KEY_REUSED);
        });
        assertThatThrownBy(() -> service.end(1, "ho_A", key)).hasMessage("IDEMPOTENCY_KEY_REUSED");
        verifyNoInteractions(repository);
    }
}
