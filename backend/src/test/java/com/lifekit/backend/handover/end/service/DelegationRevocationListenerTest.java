package com.lifekit.backend.handover.end.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.delegation.entity.DelegationStatus;
import com.lifekit.backend.delegation.event.DelegationChangedEvent;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class DelegationRevocationListenerTest {

    private final HandoverEndService end = mock(HandoverEndService.class);
    private final EntityManager entityManager = mock(EntityManager.class);
    private final DelegationRevocationListener listener = new DelegationRevocationListener(end, entityManager);

    @ParameterizedTest
    @ValueSource(longs = {201, 202})
    void usesEventActorWithoutSecurityContext(Long actor) {
        listener.onChange(event(DelegationStatus.REVOKED, actor));

        verify(end).endOnRevocation(actor, 201L, 202L, 301L);
        verify(entityManager).flush();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(longs = {203})
    void rejectsMissingOrUnrelatedActor(Long actor) {
        assertThatThrownBy(() -> listener.onChange(event(DelegationStatus.REVOKED, actor)))
                .isInstanceOfSatisfying(AuthException.class, error -> {
                    assertThat(error.getStatus()).isEqualTo(403);
                    assertThat(error.getCode()).isEqualTo("FORBIDDEN");
                });
        verifyNoInteractions(end, entityManager);
    }

    @ParameterizedTest
    @EnumSource(value = DelegationStatus.class, mode = EnumSource.Mode.EXCLUDE, names = "REVOKED")
    void ignoresOtherTransitions(DelegationStatus status) {
        listener.onChange(event(status, 201L));
        verifyNoInteractions(end, entityManager);
    }

    private DelegationChangedEvent event(DelegationStatus status, Long actor) {
        return new DelegationChangedEvent(301L, "dg_test", 201L, 202L, status, actor);
    }
}
