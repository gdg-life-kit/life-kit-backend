package com.lifekit.backend.work.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.progress.service.ProgressException;
import com.lifekit.backend.work.dto.WorkResponse.SharedField;
import com.lifekit.backend.work.repository.TaskWorkRepository;
import com.lifekit.backend.work.repository.TaskWorkRepository.Snapshot;
import com.lifekit.backend.work.repository.TaskWorkRepository.Target;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;

class ProgressSharedInfoReaderTest {

    private final TaskWorkRepository work = mock(TaskWorkRepository.class);
    private final JdbcTemplate logs = mock(JdbcTemplate.class);
    private final Clock clock = mock(Clock.class);
    private final Instant now = Instant.parse("2027-01-24T14:59:59Z");
    private final LocalDateTime end = LocalDateTime.ofInstant(now.plusSeconds(1), ZoneOffset.UTC);
    private final Snapshot snapshot = new Snapshot(3, "uid", "encrypted-label", "encrypted-value");

    private ProgressSharedInfoReader reader(String status, SnapshotDecryptor decryptor) {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("clock", clock);
        if (decryptor != null) {
            beans.registerSingleton("decryptor", decryptor);
        }
        when(clock.instant()).thenReturn(now);
        when(work.lockTarget(7, 3)).thenReturn(Optional.of(new Target("rq_a", "업무", status, end.plusDays(1), end)));
        when(work.snapshots(3)).thenReturn(List.of(snapshot));
        return new ProgressSharedInfoReader(work, logs, beans.getBeanProvider(SnapshotDecryptor.class),
                beans.getBeanProvider(Clock.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "REJECTED", "REVOKED", "EXPIRED"})
    void refusesBeforeReadingSnapshots(String status) {
        var reader = reader(status, null);
        assertThatThrownBy(() -> reader.read(7, 3)).isInstanceOf(ProgressException.class);
        verify(work, never()).snapshots(anyLong());
        verifyNoInteractions(logs);
    }

    @Test
    void missingDecryptorCannotSilentlyDropSnapshots() {
        var reader = reader("COMPLETED", null);
        assertThatThrownBy(() -> reader.read(7, 3)).isInstanceOf(NoSuchBeanDefinitionException.class);
        verifyNoInteractions(logs);
    }

    @Test
    void tokenExpiresDuringDecryption() {
        var reader = reader("IN_PROGRESS", ignored -> {
            when(clock.instant()).thenReturn(now.plusSeconds(1));
            return new SharedField("항목", "가상 값");
        });
        assertThatThrownBy(() -> reader.read(7, 3)).isInstanceOf(ProgressException.class).hasMessage("ACCESS_ENDED");
        verifyNoInteractions(logs);
    }

    @Test
    void emptyDisclosureNeedsNoDecryptor() {
        var reader = reader("ACCEPTED", null);
        when(work.snapshots(3)).thenReturn(List.of());
        when(logs.update(anyString(), eq(3L), eq(7L), eq(end.minusSeconds(1)))).thenReturn(1);
        assertThat(reader.read(7, 3)).isEmpty();
        verify(logs).update(anyString(), eq(3L), eq(7L), eq(end.minusSeconds(1)));
    }
}
