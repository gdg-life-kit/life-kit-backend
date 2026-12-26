package com.lifekit.backend.decision.service;

import static com.lifekit.backend.decision.dto.DecisionResponse.Status.*;
import static com.lifekit.backend.decision.service.DecisionException.Code.*;

import com.lifekit.backend.decision.dto.Decision;
import com.lifekit.backend.decision.dto.DecisionRequest;
import com.lifekit.backend.decision.dto.DecisionResponse;
import com.lifekit.backend.decision.repository.TaskDecisionRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TaskDecisionService {

    private final TaskDecisionRepository repository;
    private final ObjectProvider<TaskRejectionNotifier> notifier;
    private final Clock clock;

    public TaskDecisionService(TaskDecisionRepository repository, ObjectProvider<TaskRejectionNotifier> notifier,
                               ObjectProvider<Clock> clocks) {
        this.repository = repository;
        this.notifier = notifier;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    // #29가 인증한 토큰 내부 ID만 전달받는다. 회원 ID, 외부 요청 ID 또는 토큰 원문을 사용하지 않는다.
    @Transactional
    public DecisionResponse decide(long verifiedTokenId, DecisionRequest request) {
        if (verifiedTokenId <= 0) {
            throw new DecisionException(INVALID_LINK);
        }
        if (request == null || request.decision() == null) {
            throw new DecisionException(INVALID_INPUT);
        }
        var task = repository.lockByToken(verifiedTokenId).orElseThrow(() -> new DecisionException(ACCESS_ENDED));
        // 잠금 대기 중 자정을 넘길 수 있으므로 재요청도 잠금 획득 후에 기한부터 확인한다.
        var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        if (!now.isBefore(task.shareUntil()) || !now.isBefore(task.tokenExpiresAt())) {
            throw new DecisionException(ACCESS_ENDED);
        }

        var status = request.decision() == Decision.ACCEPT ? ACCEPTED : REJECTED;
        switch (task.status()) {
            case "PENDING" -> {
                repository.saveFirstDecision(task.taskId(), status, now);
                if (status == REJECTED) {
                    // 알림 연동이 없거나 저장에 실패하면 거절도 롤백해 알림 유실을 막는다.
                    notifier.getObject().notifyOwner(task.taskId());
                }
            }
            case "ACCEPTED", "IN_PROGRESS", "COMPLETED" -> {
                if (status != ACCEPTED) {
                    throw new DecisionException(REQUEST_DECIDED);
                }
            }
            case "REJECTED" -> {
                if (status != REJECTED) {
                    throw new DecisionException(REQUEST_DECIDED);
                }
            }
            case "EXPIRED", "REVOKED" -> throw new DecisionException(ACCESS_ENDED);
            default -> throw new DecisionException(REQUEST_FORBIDDEN);
        }
        return new DecisionResponse(task.requestId(), status);
    }
}
