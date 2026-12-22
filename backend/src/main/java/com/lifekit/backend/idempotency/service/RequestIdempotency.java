package com.lifekit.backend.idempotency.service;

import com.lifekit.backend.handover.end.dto.HandoverEndResponse;
import com.lifekit.backend.handover.end.service.EndIdempotency;
import com.lifekit.backend.handover.end.service.HandoverEndException;
import com.lifekit.backend.handover.start.dto.StartInput;
import com.lifekit.backend.handover.start.dto.Started;
import com.lifekit.backend.handover.start.service.StartException;
import com.lifekit.backend.handover.start.service.StartIdempotency;
import com.lifekit.backend.progress.dto.ProgressRequest;
import com.lifekit.backend.progress.service.ProgressException;
import com.lifekit.backend.progress.service.ProgressIdempotency;
import java.util.UUID;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

// 업무 서비스의 트랜잭션이 끝날 때까지 키 잠금을 유지한다. 응답 생성 실패도 함께 롤백한다.
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class RequestIdempotency implements StartIdempotency, EndIdempotency, ProgressIdempotency {

    private final IdempotencyService service;
    private final JsonMapper json;

    @Override
    public Started execute(long memberId, String delegationId, UUID key, StartInput input,
                           Supplier<StartIdempotency.Result> first, LongFunction<Started> replay) {
        try {
            var request = IdempotencyRequest.start(memberId, delegationId, key.toString(), json.valueToTree(input));
            return service.executeOnce(request, () -> {}, first, StartIdempotency.Result::handoverId,
                    id -> new StartIdempotency.Result(id, replay.apply(id))).response();
        } catch (IdempotencyException e) {
            // #64는 알 수 없는 예외를 500으로 처리하므로 공개 가능한 업무 오류만 변환한다.
            throw new StartException(switch (e.getCode()) {
                case INVALID_INPUT -> StartException.Code.INVALID_INPUT;
                case TASK_NOT_ALLOWED -> StartException.Code.TASK_NOT_ALLOWED;
                case IDEMPOTENCY_KEY_REUSED -> StartException.Code.IDEMPOTENCY_KEY_REUSED;
                default -> StartException.Code.INTERNAL_ERROR;
            });
        }
    }

    @Override
    public HandoverEndResponse execute(long memberId, String publicId, UUID key,
                                       Supplier<EndIdempotency.Result> first, LongFunction<HandoverEndResponse> replay) {
        try {
            var request = IdempotencyRequest.end(memberId, publicId, key.toString());
            return service.executeOnce(request, () -> {}, first, EndIdempotency.Result::handoverId,
                    id -> new EndIdempotency.Result(id, replay.apply(id))).response();
        } catch (IdempotencyException e) {
            throw new HandoverEndException(switch (e.getCode()) {
                case INVALID_INPUT -> HandoverEndException.Code.INVALID_INPUT;
                case FORBIDDEN -> HandoverEndException.Code.FORBIDDEN;
                case IDEMPOTENCY_KEY_REUSED -> HandoverEndException.Code.IDEMPOTENCY_KEY_REUSED;
                default -> HandoverEndException.Code.INTERNAL_ERROR;
            });
        }
    }

    @Override
    public long execute(long tokenId, UUID key, ProgressRequest input, Runnable checkAccess, LongSupplier insert) {
        try {
            // #50의 검증된 DTO를 사용한다. 생략한 note와 메모 내부 공백을 그대로 구분한다.
            var request = IdempotencyRequest.progress(tokenId, key.toString(), json.valueToTree(input));
            return service.execute(request, checkAccess, insert).resultId();
        } catch (IdempotencyException e) {
            throw new ProgressException(switch (e.getCode()) {
                case INVALID_INPUT -> ProgressException.Code.INVALID_INPUT;
                case REQUEST_FORBIDDEN -> ProgressException.Code.REQUEST_FORBIDDEN;
                case ACCESS_ENDED -> ProgressException.Code.ACCESS_ENDED;
                case WORK_COMPLETED -> ProgressException.Code.WORK_COMPLETED;
                case IDEMPOTENCY_KEY_REUSED -> ProgressException.Code.IDEMPOTENCY_KEY_REUSED;
                default -> throw e;
            });
        }
    }
}
