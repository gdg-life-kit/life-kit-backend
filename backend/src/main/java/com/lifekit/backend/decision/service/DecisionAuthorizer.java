package com.lifekit.backend.decision.service;

import com.lifekit.backend.decision.dto.Decision;

@FunctionalInterface
public interface DecisionAuthorizer {

    // #29 어댑터에서 현재 요청의 TaskLinkCredential과 ACCEPT 또는 REJECT 권한을 확인한다.
    // 같은 결정의 재요청도 검증된 토큰 ID만 반환하고, 최초 결과는 업무 잠금 후 다시 확인한다.
    long authorizeDecision(Decision decision);
}
