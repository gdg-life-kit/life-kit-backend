package com.lifekit.backend.handover.end.service;

import static com.lifekit.backend.handover.end.service.HandoverEndException.Code.*;

import com.lifekit.backend.handover.end.dto.HandoverEndResponse;
import com.lifekit.backend.handover.end.repository.HandoverEndRepository;
import com.lifekit.backend.handover.end.repository.HandoverEndRepository.Target;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class HandoverEndService {

    private final HandoverEndRepository repository;
    private final ObjectProvider<EndIdempotency> idempotency;
    private final ObjectProvider<EndLinkRevoker> links;
    private final ObjectProvider<EndSmsStopper> sms;
    private final ObjectProvider<Clock> clocks;

    @Transactional
    public HandoverEndResponse end(long memberId, String publicId, String key) {
        if (memberId <= 0) {
            throw new HandoverEndException(AUTH_REQUIRED);
        }
        if (publicId == null || !publicId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new HandoverEndException(INVALID_INPUT);
        }
        UUID requestKey = parseKey(key);
        try {
            // 필수 연동이 없는 환경에서는 부분 종료를 허용하지 않는다.
            return idempotency.getObject().execute(memberId, publicId, requestKey,
                    () -> first(memberId, publicId), id -> replay(memberId, publicId, id));
        } catch (HandoverEndException e) {
            throw e;
        } catch (RuntimeException e) {
            // SQL, 요청 키, 연동 서비스의 내부 오류를 응답으로 전달하지 않는다.
            throw new HandoverEndException(INTERNAL_ERROR);
        }
    }

    private EndIdempotency.Result first(long actor, String publicId) {
        repository.lockConnection(publicId);
        Target target = repository.lock(publicId).orElseThrow(() -> new HandoverEndException(NOT_FOUND));
        if (actor != target.ownerId() && !repository.hasActiveConnection(target, actor)) {
            throw new HandoverEndException(FORBIDDEN);
        }
        if ("ENDED".equals(target.status())) {
            throw new HandoverEndException(HANDOVER_ENDED);
        }
        return finish(actor, publicId, target);
    }

    // 해제는 HAND-05 요청 키를 만들지 않는다. 이미 종료된 인계나 다른 연결은 건드리지 않는다.
    void endOnRevocation(long actor, long owner, long delegate, long delegation) {
        if (actor != owner && actor != delegate) {
            throw new HandoverEndException(FORBIDDEN);
        }
        repository.lockActiveForDelegation(owner, delegate, delegation).ifPresent(publicId ->
                finish(actor, publicId, repository.lock(publicId).orElseThrow()));
    }

    private EndIdempotency.Result finish(long actor, String publicId, Target target) {
        repository.lockTasks(target.id());
        // 잠금 대기가 끝난 시점에 한 번만 읽고 DB의 DATETIME(6) 정밀도로 재시도 응답까지 맞춘다.
        var now = LocalDateTime.ofInstant(clocks.getIfAvailable(Clock::systemUTC).instant(), ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.MICROS);
        repository.end(target.id(), actor, now);
        links.getObject().revokeAll(target.id(), now);
        sms.getObject().stopPending(target.id(), now);
        var cleared = repository.clearUsedSettings(target, now);
        return new EndIdempotency.Result(target.id(), response(publicId, now, cleared));
    }

    private HandoverEndResponse replay(long actor, String publicId, long resultId) {
        // 대리인 연결이 해제돼도 최초 종료자에게만 확인을 제공한다. 일반 조회 권한은 복구하지 않는다.
        var target = repository.lock(publicId).orElseThrow(() -> new HandoverEndException(FORBIDDEN));
        if (target.id() != resultId || !"ENDED".equals(target.status()) || !Long.valueOf(actor).equals(target.endedBy())
                || (actor != target.ownerId() && actor != target.initiatedBy())) {
            throw new HandoverEndException(FORBIDDEN);
        }
        // HAND-05 재시도는 종료 확인만 반환한다. 이후 바뀔 수 있는 원본 설정에서 초기화 목록을 재구성하지 않는다.
        return response(publicId, target.endedAt(), List.of());
    }

    private HandoverEndResponse response(String id, LocalDateTime endedAt, List<String> cleared) {
        var seoul = endedAt.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Asia/Seoul"));
        return new HandoverEndResponse(id, HandoverEndResponse.Status.ENDED, seoul.toOffsetDateTime(), cleared);
    }

    private UUID parseKey(String key) {
        if (key == null || key.length() != 36) {
            throw new HandoverEndException(INVALID_INPUT);
        }
        try {
            UUID parsed = UUID.fromString(key);
            if (parsed.toString().equalsIgnoreCase(key)) {
                return parsed;
            }
        } catch (IllegalArgumentException ignored) {
            // 파서 예외에는 입력 키가 포함될 수 있다.
        }
        throw new HandoverEndException(INVALID_INPUT);
    }
}
