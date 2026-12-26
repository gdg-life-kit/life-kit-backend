package com.lifekit.backend.ratelimit;

import com.lifekit.backend.handover.start.service.StartException;
import com.lifekit.backend.handover.start.service.StartRateLimiter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class HandoverStartRateLimiter implements StartRateLimiter {

    private final RequestRateLimiter limiter;

    @Override
    public void check(long memberId) {
        try {
            limiter.checkHandoverStart(memberId);
        } catch (RateLimitExceededException exception) {
            // #64는 일반 예외를 내부 오류로 처리하므로 한도 초과만 시작 API의 429로 변환한다.
            throw new StartException(StartException.Code.TOO_MANY_REQUESTS);
        }
    }
}
