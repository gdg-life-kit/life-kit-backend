package com.lifekit.backend.accesslog.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.lifekit.backend.accesslog.entity.AccessLog;
import com.lifekit.backend.accesslog.repository.AccessLogRepository;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class AccessLogServiceUnitTest {

    private final AccessLogRepository repository = mock(AccessLogRepository.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final AccessLogService service = new AccessLogService(repository, manager);

    @Test
    void invalidIdIsRejectedBeforeStartingTransaction() {
        assertThatThrownBy(() -> service.readSharedInfo(0, id -> id))
                .isInstanceOf(AccessLogException.class).hasMessage("INVALID_LINK");
        verifyNoInteractions(repository, manager);
    }

    @Test
    void commitFailureAfterFlushStillBlocksResponse() {
        var status = new SimpleTransactionStatus();
        when(manager.getTransaction(any())).thenReturn(status);
        doThrow(new IllegalStateException("commit failed")).when(manager).commit(status);
        var target = mock(AccessLogRepository.Target.class);
        when(repository.lockTarget(5)).thenReturn(Optional.of(target));
        when(target.getTaskId()).thenReturn(3L);
        when(target.getHandoverStatus()).thenReturn("ACTIVE");
        when(target.getConnectionValid()).thenReturn(1);
        when(target.getTaskStatus()).thenReturn("ACCEPTED");
        when(target.getExpiresAt()).thenReturn(LocalDateTime.MAX);
        when(target.getShareUntil()).thenReturn(LocalDateTime.MAX);

        assertThatThrownBy(() -> service.readSharedInfo(5, id -> id))
                .isInstanceOf(AccessLogException.class).hasMessage("INTERNAL_ERROR").hasNoCause();
        var order = inOrder(repository, manager);
        order.verify(repository).saveAndFlush(any(AccessLog.class));
        order.verify(manager).commit(status);
    }
}
