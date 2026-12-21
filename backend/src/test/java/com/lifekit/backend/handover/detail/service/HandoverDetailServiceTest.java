package com.lifekit.backend.handover.detail.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.handover.detail.dto.HandoverDetailResponse;
import com.lifekit.backend.handover.detail.dto.HandoverDetailResponse.*;
import com.lifekit.backend.handover.detail.repository.HandoverDetailRepository;
import com.lifekit.backend.handover.detail.repository.HandoverDetailRepository.Header;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;

class HandoverDetailServiceTest {

    private static final OffsetDateTime START = OffsetDateTime.parse("2027-01-01T00:00:00+09:00");
    private final HandoverDetailRepository repository = mock(HandoverDetailRepository.class);
    private final HandoverDetailService service = new HandoverDetailService(repository);

    @Test
    void requiresMemberBeforeLookup() {
        assertThatThrownBy(() -> service.detail(0, "ho_a")).hasMessage("AUTH_REQUIRED");
        verifyNoInteractions(repository);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "ho/a", "ho.1", "인계", "ho_a\n"})
    void rejectsMalformedPublicId(String id) {
        assertThatThrownBy(() -> service.detail(1, id)).isInstanceOf(HandoverDetailException.class)
                .hasMessage("INVALID_INPUT");
        verifyNoInteractions(repository);
    }

    @Test
    void enforcesLengthAndOnlyLooksUpPublicIds() {
        String id = "A-0_" + "a".repeat(60);
        assertThatThrownBy(() -> service.detail(1, id + "a")).hasMessage("INVALID_INPUT");
        assertThatThrownBy(() -> service.detail(1, id)).hasMessage("NOT_FOUND");
        verify(repository).findHeader(id, 1);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void doesNotExposeSqlErrors() {
        when(repository.findHeader("ho_a", 1)).thenThrow(new DataAccessResourceFailureException("test-detail"));
        assertThatThrownBy(() -> service.detail(1, "ho_a")).hasMessage("INTERNAL_ERROR").hasNoCause();
    }

    @Test
    void preservesCompletionMemoAndRedactsSensitiveFieldsInLogs() {
        var header = new Header(7, true, "test-owner", "ENDED", START);
        var entry = new Entry(RecordType.COMPLETE, "test-note", START.plusHours(1));
        var task = new Request("test-request", "test-title", "test-recipient", TaskStatus.COMPLETED,
                DeliveryStatus.SENT, START.plusDays(1), List.of(entry));
        when(repository.findHeader("test-id", 1)).thenReturn(Optional.of(header));
        when(repository.findRequests(7)).thenReturn(List.of(task));
        HandoverDetailResponse response = service.detail(1, "test-id");
        assertThat(response.status()).isEqualTo(Status.ENDED);
        assertThat(response.requests().getFirst().records().getFirst().note()).isEqualTo("test-note");
        assertThat(List.of(header, response, task, entry).toString()).doesNotContain("test-");
    }
}
