package com.lifekit.backend.progress.service;

import com.lifekit.backend.progress.dto.ProgressRequest;
import java.util.UUID;
import java.util.function.LongSupplier;

// #40의 execute에 연결한다. 키 선점 후 본문 비교 전에 매번 checkAccess를 호출하고,
// 최초 요청에만 insert를 실행한다. 같은 트랜잭션에서 최초 기록의 내부 ID를 반환한다.
@FunctionalInterface
public interface ProgressIdempotency {
    long execute(long tokenId, UUID key, ProgressRequest request, Runnable checkAccess, LongSupplier insert);
}
