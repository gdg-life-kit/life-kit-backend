package com.lifekit.backend.handover.allowed.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.handover.allowed.dto.AllowedTasksResponse.Item;
import com.lifekit.backend.handover.allowed.repository.AllowedTaskRepository;
import com.lifekit.backend.handover.allowed.repository.AllowedTaskRepository.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.dao.DataAccessResourceFailureException;

class AllowedTaskServiceTest {

    private final AllowedTaskRepository repository = mock(AllowedTaskRepository.class);
    private final DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
    private final AllowedTaskService service = new AllowedTaskService(repository, beans.getBeanProvider(Clock.class));

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void requiresAuthenticatedMember(long memberId) {
        assertThatThrownBy(() -> service.list(memberId, "dl_A")).hasMessage("AUTH_REQUIRED");
        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "dl/A", "dl.1", "dl_A\n", "연결"})
    void rejectsInvalidDelegationId(String id) {
        assertThatThrownBy(() -> service.list(2, id)).isInstanceOf(AllowedTaskException.class)
                .hasMessage("INVALID_INPUT");
        verifyNoInteractions(repository);
    }

    @Test
    void enforcesPublicIdLengthBeforeLookup() {
        String id = "D-1_" + "x".repeat(60);
        assertThatThrownBy(() -> service.list(2, id + "x")).hasMessage("INVALID_INPUT");
        assertThatThrownBy(() -> service.list(2, id)).hasMessage("NOT_FOUND");
        verify(repository).findConnection(id, 2);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void protectsStoredNamesAndUsesUtcAtDatabasePrecision() {
        var fixed = Clock.fixed(Instant.parse("2027-01-01T15:00:00.123456789Z"), ZoneId.of("Asia/Seoul"));
        beans.registerSingleton("clock", fixed);
        var connection = new Connection(10, true, "test-owner", 9);
        var item = new Item("test-id", "test-title", "test-assignee", LocalDate.of(2027, 1, 31));
        var rows = new ArrayList<>(List.of(item));
        when(repository.findConnection("test-link", 2)).thenReturn(Optional.of(connection));
        when(repository.findEligible(10, 2, LocalDateTime.parse("2027-01-01T15:00:00.123456"))).thenReturn(rows);
        var result = service.list(2, "test-link");
        rows.clear();
        assertThat(result.items()).containsExactly(item);
        assertThat(List.of(result, connection, item).toString()).doesNotContain("test-");
    }

    @Test
    void suppressesDatabaseErrorDetails() {
        when(repository.findConnection("dl_A", 2)).thenThrow(new DataAccessResourceFailureException("test-error"));
        assertThatThrownBy(() -> service.list(2, "dl_A")).hasMessage("INTERNAL_ERROR").hasNoCause();
    }
}
