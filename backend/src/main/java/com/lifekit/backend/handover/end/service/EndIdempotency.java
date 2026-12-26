package com.lifekit.backend.handover.end.service;

import com.lifekit.backend.handover.end.dto.HandoverEndResponse;
import java.util.UUID;
import java.util.function.LongFunction;
import java.util.function.Supplier;

public interface EndIdempotency {

    record Result(long handoverId, HandoverEndResponse response) {}

    // #40에서 회원·실제 경로·키를 선점한 뒤 최초 실행 또는 저장된 인계 ID 확인 중 하나만 호출한다.
    // 종료 변경과 결과 ID 저장은 반드시 호출자의 트랜잭션에 참여한다.
    HandoverEndResponse execute(long memberId, String publicId, UUID key,
                                Supplier<Result> first, LongFunction<HandoverEndResponse> replay);
}
