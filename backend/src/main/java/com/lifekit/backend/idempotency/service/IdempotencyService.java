package com.lifekit.backend.idempotency.service;

import com.lifekit.backend.idempotency.repository.IdempotencyKeyRepository;
import java.util.function.LongSupplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class IdempotencyService {

    private final IdempotencyKeyRepository repository;

    public record Result(long resultId, boolean replayed) {}

    // 인증과 입력 검증을 마친 요청만 받는다. 업무 저장과 발송 예약은 이 트랜잭션에 참여해야 한다.
    @Transactional
    public Result execute(IdempotencyRequest request, Runnable checkAccess, LongSupplier operation) {
        byte[] hash = request.hash();
        repository.claim(request.actorType.name(), request.actorId, request.path, request.key, hash);
        var claim = repository.lockClaim(request.actorType, request.actorId, request.path, request.key);

        // 잠금 대기 중에도 기한이 지날 수 있다. 이전 결과를 반환하기 직전에도 조회 권한을 확인한다.
        // HAND-05의 신규 종료 가능 여부는 operation에서만 검사해야 종료 확인을 재요청할 수 있다.
        checkAccess.run();
        if (!claim.matches(hash)) {
            throw new IdempotencyException(IdempotencyException.Code.IDEMPOTENCY_KEY_REUSED);
        }
        var existing = claim.resultId();
        if (existing.isPresent()) {
            return new Result(existing.getAsLong(), true);
        }

        long id = operation.getAsLong();
        claim.complete(id);
        return new Result(id, false);
    }
}
