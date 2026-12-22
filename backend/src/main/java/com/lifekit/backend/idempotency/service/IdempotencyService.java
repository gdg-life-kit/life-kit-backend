package com.lifekit.backend.idempotency.service;

import com.lifekit.backend.idempotency.repository.IdempotencyKeyRepository;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class IdempotencyService {

    private final IdempotencyKeyRepository repository;
    private final IdempotencyAccessGuard guard;

    public record Result(long resultId, boolean replayed) {}

    // 인증과 입력 검증을 마친 요청만 받는다. 업무 저장과 발송 예약은 이 트랜잭션에 참여해야 한다.
    @Transactional
    public Result execute(IdempotencyRequest request, Runnable checkAccess, LongSupplier operation) {
        return execute(request, checkAccess, () -> {}, operation);
    }

    // 재시도에도 토큰 만료·회수는 확인한다. 종료·완료 가능 여부는 최초 실행에만 검사한다.
    @Transactional
    public Result execute(IdempotencyRequest request, Runnable checkAccess,
                          Runnable checkNewOperation, LongSupplier operation) {
        return executeOnce(request, checkAccess, () -> {
            checkNewOperation.run();
            return new Result(operation.getAsLong(), false);
        }, Result::resultId, id -> new Result(id, true));
    }

    // 최초 응답은 업무 서비스가 만든 객체를 유지하고 재시도는 저장된 ID로만 다시 구성한다.
    // 호출자는 이 서비스의 execute 또는 업무 트랜잭션에 참여하는 RequestIdempotency다.
    @Transactional(propagation = Propagation.MANDATORY)
    <T> T executeOnce(IdempotencyRequest request, Runnable checkAccess, Supplier<T> first,
                      ToLongFunction<T> resultId, LongFunction<T> replay) {
        byte[] hash = request.hash();
        repository.claim(request.actorType.name(), request.actorId, request.path, request.key, hash);
        var claim = repository.lockClaim(request.actorType, request.actorId, request.path, request.key);

        // 잠금 대기 중에도 기한이 지날 수 있다. 이전 결과를 반환하기 직전에도 조회 권한을 확인한다.
        // HAND-05는 동일 주체의 종료 확인 권한과 진행 중 인계의 상세 조회 권한을 구분한다.
        checkAccess.run();
        var existing = claim.resultId();
        // 재요청이면 결과가 현재 주체에게 속하는지도 확인한다. 종료된 링크에는 본문 충돌 여부도 노출하지 않는다.
        guard.check(request, existing);
        if (!claim.matches(hash)) {
            throw new IdempotencyException(IdempotencyException.Code.IDEMPOTENCY_KEY_REUSED);
        }
        if (existing.isPresent()) {
            return replay.apply(existing.getAsLong());
        }

        T result = first.get();
        claim.complete(resultId.applyAsLong(result));
        // 결과 참조 제약 위반도 호출한 업무 서비스가 처리할 수 있도록 커밋 전에 반영한다.
        repository.flush();
        return result;
    }
}
