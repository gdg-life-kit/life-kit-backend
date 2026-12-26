package com.lifekit.backend.handover.end.service;

import java.time.LocalDateTime;

@FunctionalInterface
public interface EndLinkRevoker {
    // #29 연동 시 완료·거절 업무를 포함한 모든 링크를 같은 트랜잭션에서 회수한다.
    void revokeAll(long handoverId, LocalDateTime now);
}
