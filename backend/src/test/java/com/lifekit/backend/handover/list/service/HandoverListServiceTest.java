package com.lifekit.backend.handover.list.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.handover.list.dto.HandoverListResponse.Role;
import com.lifekit.backend.handover.list.dto.HandoverListResponse.Status;
import com.lifekit.backend.handover.list.dto.HandoverListResponse.Summary;
import com.lifekit.backend.handover.list.repository.HandoverListRepository;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;

class HandoverListServiceTest {

    private final HandoverListRepository repository = mock(HandoverListRepository.class);
    private final HandoverListService service = new HandoverListService(repository);

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void rejectsMissingPrincipalBeforeQuery(long memberId) {
        assertThatThrownBy(() -> service.list(memberId)).isInstanceOf(HandoverListException.class)
                .hasMessage("AUTH_REQUIRED");
        verifyNoInteractions(repository);
    }

    @Test
    void returnsEmptyListForAuthorizedMemberWithoutHistory() {
        when(repository.findVisibleTo(5)).thenReturn(List.of());
        assertThat(service.list(5).items()).isEmpty();
        verify(repository).findVisibleTo(5);
    }

    @Test
    void masksDatabaseErrorDetails() {
        when(repository.findVisibleTo(1)).thenThrow(new DataAccessResourceFailureException("test-only detail"));
        assertThatThrownBy(() -> service.list(1)).isInstanceOf(HandoverListException.class)
                .hasMessage("INTERNAL_ERROR").hasNoCause();
    }

    @Test
    void copiesRowsAndKeepsIdentifiersAndNamesOutOfLogs() {
        var item = new Summary("ho_test", "테스트소유자", Status.ACTIVE,
                OffsetDateTime.parse("2027-01-01T00:00:00+09:00"), Role.OWNER);
        var rows = new ArrayList<>(List.of(item));
        when(repository.findVisibleTo(1)).thenReturn(rows);
        var response = service.list(1);
        rows.clear();
        assertThat(response.items()).containsExactly(item);
        assertThat(response.toString()).doesNotContain(item.handoverId(), item.ownerName());
        assertThat(item.toString()).doesNotContain(item.handoverId(), item.ownerName());
    }
}
