package com.lifekit.backend.ratelimit;

import com.lifekit.backend.decision.service.DecisionRateLimiter;
import com.lifekit.backend.preview.service.PreviewRateLimiter;
import com.lifekit.backend.progress.service.ProgressRateLimiter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 세 업무 서비스가 #29 인증 후 전달하는 내부 토큰 ID만 사용한다.
// API별 한도 판별과 요청 내 중복 방지는 동일한 요청 범위의 제한기에 맡긴다.
@Component
@RequiredArgsConstructor
public class TaskLinkRateLimiter implements PreviewRateLimiter, DecisionRateLimiter, ProgressRateLimiter {

    private final RequestRateLimiter limiter;

    @Override
    public void checkTaskLink(long tokenId) {
        limiter.checkTaskLink(tokenId);
    }

    @Override
    public void checkInvalidLink() {
        limiter.checkInvalidLink();
    }
}
