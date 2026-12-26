package com.lifekit.backend.notification.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.notification.entity.NotificationType;
import com.lifekit.backend.notification.repository.NotificationRepository;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;

class NotificationServiceTest {

    private final NotificationRepository repository = mock(NotificationRepository.class);
    private final NotificationService service = new NotificationService(repository);

    @Test
    void rejectsMissingDelegationBeforeSaving() {
        assertThatIllegalArgumentException().isThrownBy(() ->
                service.create("event", 1, NotificationType.DELEGATION_REJECTED, "제목", "내용", null, null, null));
        verifyNoInteractions(repository);
    }

    @Test
    void repeatedReadSucceedsForOwnerOnly() {
        when(repository.markUnreadAsRead(1, "nt_test")).thenReturn(1, 0);
        when(repository.existsByUserIdAndPublicId(1, "nt_test")).thenReturn(true);
        service.markRead(1, "nt_test");
        service.markRead(1, "nt_test");
        verify(repository, times(1)).existsByUserIdAndPublicId(1, "nt_test");
        assertThatThrownBy(() -> service.markRead(2, "nt_test")).isInstanceOf(NoSuchElementException.class);
    }
}
