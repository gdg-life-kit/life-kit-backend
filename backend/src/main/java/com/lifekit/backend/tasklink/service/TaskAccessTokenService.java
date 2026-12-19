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
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class TaskAccessTokenService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern TOKEN_FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");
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

    // 업무 ID는 요청에서 받지 않는다. 이후 LINK 처리에서 해당 업무의 현재 상태와 인계 종료 여부를 검사한다.
    @Transactional(readOnly = true)
    public long resolveTaskId(String token) {
        return resolve(token).handoverTaskId();
    }

    // 감사 기록 및 LINK-04 주체 식별용 내부 값이다. 외부 응답에는 노출하지 않는다.
    public record VerifiedAccess(long tokenId, long handoverTaskId) {}

    @Transactional(readOnly = true)
    public VerifiedAccess resolve(String token) {
        if (token == null || !TOKEN_FORMAT.matcher(token).matches()) {
            throw new TaskLinkException(INVALID_LINK);
        }
        var access = repository.findByTokenHash(hash(token))
                .orElseThrow(() -> new TaskLinkException(INVALID_LINK));
        if (access.endedAt(nowUtc())) {
            throw new TaskLinkException(ACCESS_ENDED);
        }
        return new VerifiedAccess(access.id(), access.handoverTaskId());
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
