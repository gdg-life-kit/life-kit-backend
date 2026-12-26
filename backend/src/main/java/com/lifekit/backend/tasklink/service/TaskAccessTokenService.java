package com.lifekit.backend.tasklink.service;

import static com.lifekit.backend.tasklink.service.TaskLinkException.Code.*;

import com.lifekit.backend.tasklink.entity.TaskAccessToken;
import com.lifekit.backend.tasklink.repository.TaskAccessTokenRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class TaskAccessTokenService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private final TaskAccessTokenRepository repository;
    private final Clock clock;

    @Autowired
    public TaskAccessTokenService(TaskAccessTokenRepository repository) {
        this(repository, Clock.systemUTC());
    }

    TaskAccessTokenService(TaskAccessTokenRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    // 발송 시점에만 원문이 필요하다. 로그나 응답 DTO에 자동으로 포함되지 않도록 분리한다.
    public static final class IssuedToken {
        private final String value;

        private IssuedToken(String value) {
            this.value = value;
        }

        public String forDelivery() {
            return value;
        }

        @Override
        public String toString() {
            return "[REDACTED]";
        }
    }

    // #21에서 공유 종료일 다음 날 한국 자정을 UTC로 변환한 값을 그대로 사용한다.
    public IssuedToken issue(long handoverTaskId, LocalDateTime shareUntilUtc) {
        if (shareUntilUtc == null) {
            throw new IllegalArgumentException("공유 종료 시각이 필요합니다.");
        }
        repository.lockActiveHandover(handoverTaskId).orElseThrow(() -> new TaskLinkException(ACCESS_ENDED));
        var deadline = repository.lockPendingDeadline(handoverTaskId)
                .orElseThrow(() -> new TaskLinkException(ACCESS_ENDED));
        if (!deadline.equals(shareUntilUtc.truncatedTo(ChronoUnit.MICROS))) {
            throw new TaskLinkException(ACCESS_ENDED);
        }
        LocalDateTime now = nowUtc();
        if (!now.isBefore(deadline)) {
            throw new TaskLinkException(ACCESS_ENDED);
        }
        // 재발송이 확정된 경우에만 재발급한다. 새 토큰 저장 실패 시 회수도 함께 롤백된다.
        repository.revokeByTaskIds(Set.of(handoverTaskId), now);
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        repository.save(new TaskAccessToken(handoverTaskId, hash(value), deadline, now));
        return new IssuedToken(value);
    }

    // 업무 ID는 요청에서 받지 않는다. 링크가 가리키는 한 업무만 접근 대상으로 삼는다.
    public long resolveTaskId(String token) {
        return resolve(token).handoverTaskId();
    }

    // 감사 기록 및 LINK-04 주체 식별용 내부 값이다. 외부 응답에는 노출하지 않는다.
    public record VerifiedAccess(long tokenId, long handoverTaskId) {}

    public VerifiedAccess resolve(String token) {
        return authorize(token, TaskLinkAction.PREVIEW).access();
    }

    public record Authorization(VerifiedAccess access, boolean repeatedDecision) {}

    // LINK-03 전용. #44의 독립 트랜잭션과 잠금이 겹치지 않도록 업무 트랜잭션 전에 호출한다.
    // 만료·회수된 토큰도 거부 이력을 위해 식별한다. 이 ID는 접근 허가가 아니며,
    // #44 readSharedInfo 안에서 권한을 재검사하고 열람 기록을 커밋한 뒤에만 정보를 반환한다.
    @Transactional(propagation = Propagation.NEVER)
    public long identifyForAccessLog(TaskLinkCredential credential) {
        if (credential == null) {
            throw new TaskLinkException(INVALID_LINK);
        }
        return repository.findIdForAccessLog(hash(credential.value()))
                .orElseThrow(() -> new TaskLinkException(INVALID_LINK));
    }

    // HTTP 경로에서는 업무 서비스가 시작한 트랜잭션 안에서만 잠금을 획득한다.
    @Transactional(propagation = Propagation.MANDATORY)
    public Authorization authorizeRequest(TaskLinkCredential credential, TaskLinkAction action) {
        if (credential == null) {
            throw new TaskLinkException(INVALID_LINK);
        }
        return authorize(credential.value(), action);
    }

    // 실제 조회·변경과 같은 트랜잭션에서 호출해야 권한 확인 이후에도 잠금이 유지된다.
    public Authorization authorize(String token, TaskLinkAction action) {
        var access = liveToken(token);
        var current = repository.lockCurrentAccess(access.id(), access.handoverTaskId())
                .orElseThrow(() -> new TaskLinkException(ACCESS_ENDED));
        boolean repeated = checkCurrent(current, action);
        return new Authorization(new VerifiedAccess(access.id(), access.handoverTaskId()), repeated);
    }

    // LINK-02·04의 사전 검사 결과는 요청 제한과 업무 잠금에 쓸 토큰 ID다.
    // #48은 결정 저장 전, #50은 멱등 키 선점 후 재조회·저장 전에 잠금으로 권한을 다시 확인한다.
    @Transactional(propagation = Propagation.MANDATORY)
    public long precheckWrite(TaskLinkCredential credential, TaskLinkAction action) {
        if (credential == null) {
            throw new TaskLinkException(INVALID_LINK);
        }
        var access = liveToken(credential.value());
        var current = repository.findAccessForWrite(access.id(), access.handoverTaskId())
                .orElseThrow(() -> new TaskLinkException(ACCESS_ENDED));
        checkCurrent(current, action);
        return access.id();
    }

    private TaskAccessTokenRepository.Access liveToken(String token) {
        if (!TaskLinkCredential.validFormat(token)) {
            throw new TaskLinkException(INVALID_LINK);
        }
        var access = repository.findByTokenHash(hash(token))
                .orElseThrow(() -> new TaskLinkException(INVALID_LINK));
        if (access.endedAt(nowUtc())) {
            throw new TaskLinkException(ACCESS_ENDED);
        }
        return access;
    }

    private boolean checkCurrent(TaskAccessTokenRepository.CurrentAccess current, TaskLinkAction action) {
        // 잠금을 기다리는 중에도 기한이 지날 수 있다. 토큰과 현재 업무 기한 중 먼저 끝나는 시각을 따른다.
        var now = nowUtc();
        if (current.getShareUntil() == null || !now.isBefore(current.getShareUntil())
                || !now.isBefore(current.getExpiresAt())) {
            throw new TaskLinkException(ACCESS_ENDED);
        }
        return action.check(current.getTaskStatus());
    }

    public int revokeForTasks(Set<Long> handoverTaskIds) {
        if (handoverTaskIds.isEmpty()) {
            return 0;
        }
        return repository.revokeByTaskIds(handoverTaskIds, nowUtc());
    }

    private LocalDateTime nowUtc() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", e);
        }
    }
}
