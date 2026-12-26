package com.lifekit.backend.tasklink.service;

import com.lifekit.backend.handover.end.service.EndLinkRevoker;
import com.lifekit.backend.tasklink.repository.TaskAccessTokenRepository;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class HandoverLinkRevoker implements EndLinkRevoker {

    private final TaskAccessTokenRepository tokens;

    // #60이 인계와 업무를 잠근 뒤 전달한 종료 시각을 사용한다. 문자 중단 실패 시 회수도 함께 취소한다.
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeAll(long handoverId, LocalDateTime now) {
        tokens.revokeByHandoverId(handoverId, now);
    }
}
