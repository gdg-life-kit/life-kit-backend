package com.lifekit.backend.work.service;

import java.util.function.LongFunction;

public interface WorkAccess {
    // #44가 토큰으로 업무를 식별하고 같은 트랜잭션에서 reader를 호출한다.
    // 거부 이력은 별도로 보존하고 열람 기록 커밋 성공 후에만 결과를 넘긴다.
    <T> T readSharedInfo(long tokenId, LongFunction<T> reader);
}
