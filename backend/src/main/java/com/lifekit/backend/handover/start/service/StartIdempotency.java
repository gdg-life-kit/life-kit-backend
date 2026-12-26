package com.lifekit.backend.handover.start.service;

import com.lifekit.backend.handover.start.dto.StartInput;
import com.lifekit.backend.handover.start.dto.Started;
import java.util.UUID;
import java.util.function.LongFunction;
import java.util.function.Supplier;

@FunctionalInterface
public interface StartIdempotency {

    record Result(long handoverId, Started response) {}

    // #40 연동 시 같은 트랜잭션에서 키를 선점하고 최초 실행 또는 기존 인계 확인 중 하나만 호출한다.
    Started execute(long memberId, String delegationId, UUID key, StartInput input,
                    Supplier<Result> first, LongFunction<Started> replay);
}
