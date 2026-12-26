package com.lifekit.backend.handover.start.service;

import com.lifekit.backend.sms.service.SmsMessageService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Fallback;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Fallback // #64의 테스트가 별도 예약 대역을 등록하면 해당 빈을 우선한다.
public class HandoverSmsQueue implements TaskSmsQueue {

    private final SmsMessageService messages;

    // 인계와 같은 트랜잭션에서 예약만 저장한다. 발급과 발송은 커밋 후 발송 작업자가 담당한다.
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(long handoverTaskId, String phone) {
        messages.enqueue(handoverTaskId, phone);
    }
}
