package com.lifekit.backend.handover.end.service;

import com.lifekit.backend.sms.entity.SmsMessage;
import com.lifekit.backend.sms.repository.SmsMessageRepository;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Fallback;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Fallback
public class HandoverSmsStopper implements EndSmsStopper {

    private final SmsMessageRepository messages;

    // #60이 인계와 업무를 잠근 뒤 호출한다. 이미 발송을 시도한 건은 접수 조회를 유지한다.
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void stopPending(long handoverId, LocalDateTime now) {
        messages.lockPendingForHandover(handoverId).forEach(SmsMessage::stopForEndedHandover);
    }
}
