package com.lifekit.backend.decision.service;

import static com.lifekit.backend.decision.dto.Decision.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.decision.dto.DecisionRequest;
import com.lifekit.backend.decision.dto.DecisionResponse;
import com.lifekit.backend.decision.repository.TaskDecisionRepository;
import com.lifekit.backend.decision.repository.TaskDecisionRepository.Target;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

class TaskDecisionServiceTest {

    private final TaskDecisionRepository repository = mock(TaskDecisionRepository.class);
    private final TaskRejectionNotifier notifier = mock(TaskRejectionNotifier.class);
    private final LocalDateTime now = LocalDateTime.of(2027, 1, 24, 15, 0);
    private final TaskDecisionService service;
    private final DecisionRequest accept = new DecisionRequest(ACCEPT);
    private final DecisionRequest reject = new DecisionRequest(REJECT);

    TaskDecisionServiceTest() {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("clock", Clock.fixed(now.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
        beans.registerSingleton("notifier", notifier);
        service = new TaskDecisionService(repository, beans.getBeanProvider(TaskRejectionNotifier.class),
                beans.getBeanProvider(Clock.class));
    }

    @Test
    void rejectsMissingInputBeforeQuery() {
        assertThatThrownBy(() -> service.decide(0, accept)).hasMessage("INVALID_LINK");
        assertThatThrownBy(() -> service.decide(1, null)).hasMessage("INVALID_INPUT");
        assertThatThrownBy(() -> service.decide(1, new DecisionRequest(null))).hasMessage("INVALID_INPUT");
        verifyNoInteractions(repository, notifier);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACCEPTED", "IN_PROGRESS", "COMPLETED"})
    void acceptedDecisionRemainsTheSameAfterProgress(String status) {
        givenStatus(status);
        assertThat(service.decide(1, accept)).isEqualTo(new DecisionResponse("rq_a", DecisionResponse.Status.ACCEPTED));
        assertThatThrownBy(() -> service.decide(1, reject)).hasMessage("REQUEST_DECIDED");
        verify(repository, never()).saveFirstDecision(anyLong(), any(), any());
        verifyNoInteractions(notifier);
    }

    @Test
    void repeatedRejectionDoesNotNotifyAgain() {
        givenStatus("REJECTED");
        assertThat(service.decide(1, reject).status()).isEqualTo(DecisionResponse.Status.REJECTED);
        assertThatThrownBy(() -> service.decide(1, accept)).hasMessage("REQUEST_DECIDED");
        verify(repository, never()).saveFirstDecision(anyLong(), any(), any());
        verifyNoInteractions(notifier);
    }

    @ParameterizedTest
    @ValueSource(strings = {"EXPIRED", "REVOKED", "UNKNOWN"})
    void deniesClosedOrUnexpectedStates(String status) {
        givenStatus(status);
        assertThatThrownBy(() -> service.decide(1, reject)).isInstanceOf(DecisionException.class)
                .hasMessage(status.equals("UNKNOWN") ? "REQUEST_FORBIDDEN" : "ACCESS_ENDED");
        verifyNoInteractions(notifier);
    }

    private void givenStatus(String status) {
        when(repository.lockByToken(1)).thenReturn(Optional.of(
                new Target(3, "rq_a", status, now.plusDays(1), now.plusDays(2))));
    }
}
