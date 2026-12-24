package com.lifekit.backend.tasklink.service;

import static com.lifekit.backend.tasklink.service.TaskLinkException.Code.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.tasklink.repository.TaskAccessTokenRepository;
import com.lifekit.backend.tasklink.repository.TaskAccessTokenRepository.Access;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TaskAccessTokenServiceTest {

    private final TaskAccessTokenRepository repository = mock(TaskAccessTokenRepository.class);
    private final LocalDateTime midnightInKorea = LocalDateTime.of(2026, 12, 18, 15, 0);
    private final TaskAccessTokenService service = at(midnightInKorea);

    private TaskAccessTokenService at(LocalDateTime utc) {
        return new TaskAccessTokenService(repository,
                Clock.fixed(utc.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    }

    @Test
    void rejectsMissingMalformedAndJwtShapedInputBeforeLookup() {
        for (String value : new String[] {null, "", " ", "a.b.c", "x".repeat(44)}) {
            assertThatThrownBy(() -> service.resolveTaskId(value))
                    .isInstanceOf(TaskLinkException.class).hasMessage(INVALID_LINK.name());
        }
        verifyNoInteractions(repository);
    }

    @Test
    void expiryIsExclusiveEvenWithoutScheduledCleanup() {
        var before = at(midnightInKorea.minusNanos(1000));
        when(repository.lockActiveHandover(7)).thenReturn(Optional.of(1L));
        when(repository.lockPendingDeadline(7)).thenReturn(Optional.of(midnightInKorea));
        String token = before.issue(7, midnightInKorea).forDelivery();
        when(repository.findByTokenHash(anyString())).thenReturn(
                Optional.of(new Access(11, 7, midnightInKorea, null)));
        var current = mock(TaskAccessTokenRepository.CurrentAccess.class);
        when(repository.lockCurrentAccess(11, 7)).thenReturn(Optional.of(current));
        when(current.getShareUntil()).thenReturn(midnightInKorea);
        when(current.getExpiresAt()).thenReturn(midnightInKorea.plusHours(1));
        assertThatThrownBy(() -> service.authorize(token, TaskLinkAction.READ_WORK))
                .isInstanceOf(TaskLinkException.class).hasMessage(ACCESS_ENDED.name());
        when(current.getTaskStatus()).thenReturn("PENDING");
        assertThat(before.resolveTaskId(token)).isEqualTo(7);
        assertThatThrownBy(() -> service.resolveTaskId(token))
                .isInstanceOf(TaskLinkException.class).hasMessage(ACCESS_ENDED.name());
        assertThatThrownBy(() -> service.issue(7, midnightInKorea))
                .isInstanceOf(TaskLinkException.class).hasMessage(ACCESS_ENDED.name());
    }

    @Test
    void shortenedDeadlineTakesPrecedenceOverStatusAndTokenExpiry() {
        var later = midnightInKorea.plusHours(1);
        when(repository.lockActiveHandover(7)).thenReturn(Optional.of(1L));
        when(repository.lockPendingDeadline(7)).thenReturn(Optional.of(later));
        String value = service.issue(7, later).forDelivery();
        when(repository.findByTokenHash(anyString())).thenReturn(Optional.of(new Access(11, 7, later, null)));
        var current = mock(TaskAccessTokenRepository.CurrentAccess.class);
        when(repository.lockCurrentAccess(11, 7)).thenReturn(Optional.of(current));
        when(current.getShareUntil()).thenReturn(midnightInKorea);
        when(current.getExpiresAt()).thenReturn(later);
        when(current.getTaskStatus()).thenReturn("PENDING");
        assertThatThrownBy(() -> service.authorize(value, TaskLinkAction.READ_WORK))
                .isInstanceOf(TaskLinkException.class).hasMessage(ACCESS_ENDED.name());
        assertThatThrownBy(() -> at(midnightInKorea.minusNanos(1000)).authorize(value, TaskLinkAction.READ_WORK))
                .isInstanceOf(TaskLinkException.class).hasMessage(REQUEST_FORBIDDEN.name());
    }

    @Test
    void doesNotPrintTheDeliverySecret() {
        when(repository.lockActiveHandover(1)).thenReturn(Optional.of(1L));
        when(repository.lockPendingDeadline(1)).thenReturn(Optional.of(midnightInKorea.plusHours(1)));
        var issued = service.issue(1, midnightInKorea.plusHours(1));
        assertThat(issued.forDelivery().matches("[A-Za-z0-9_-]{43}")).isTrue();
        assertThat(issued.toString()).isEqualTo("[REDACTED]");
    }

    @Test
    void emptyRevocationHasNoSideEffects() {
        assertThat(service.revokeForTasks(Set.of())).isZero();
        verifyNoInteractions(repository);
    }
}
