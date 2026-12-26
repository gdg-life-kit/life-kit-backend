package com.lifekit.backend.decision.service;

import static com.lifekit.backend.decision.service.DecisionException.Code.INVALID_LINK;

import com.lifekit.backend.decision.dto.DecisionRequest;
import com.lifekit.backend.decision.dto.DecisionResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class DecisionRequestService {

    private final ObjectProvider<DecisionAuthorizer> authorizers;
    private final ObjectProvider<DecisionRateLimiter> limits;
    private final TaskDecisionService decisions;

    // #29의 권한 검증과 업무 결정 저장이 같은 트랜잭션에 참여한다.
    @Transactional
    public DecisionResponse decide(DecisionRequest request) {
        if (request == null || request.decision() == null) {
            throw new DecisionException(DecisionException.Code.INVALID_INPUT);
        }
        // 선행 연동이 없을 때 인증이나 요청 제한을 생략하지 않는다.
        var limiter = limits.getObject();
        long tokenId;
        try {
            tokenId = authorizers.getObject().authorizeDecision(request.decision());
            if (tokenId <= 0) {
                throw new DecisionException(INVALID_LINK);
            }
        } catch (DecisionException e) {
            // 만료·회수 및 권한 부족은 잘못된 링크로 집계하지 않는다.
            if (e.getCode() == INVALID_LINK) {
                limiter.checkInvalidLink();
            }
            throw e;
        }
        limiter.checkTaskLink(tokenId);
        return decisions.decide(tokenId, request);
    }
}
