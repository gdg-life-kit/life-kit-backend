package com.lifekit.backend.accesslog.service;

import static com.lifekit.backend.accesslog.service.AccessLogException.Code.*;

import com.lifekit.backend.accesslog.dto.AccessHistory;
import com.lifekit.backend.accesslog.entity.AccessLog;
import com.lifekit.backend.accesslog.repository.AccessLogRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.function.LongFunction;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AccessLogService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final AccessLogRepository repository;
    private final TransactionTemplate transaction;
    private final Clock clock;

    @Autowired
    public AccessLogService(AccessLogRepository repository, PlatformTransactionManager manager) {
        this(repository, manager, Clock.systemUTC());
    }

    AccessLogService(AccessLogRepository repository, PlatformTransactionManager manager, Clock clock) {
        this.repository = repository;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    // LINK-03 전용. #29에서 원문 대조로 식별한 내부 ID만 받는다. 만료·회수 판정은 기록을 위해 여기서 한다.
    // 상위 요청이 인계·업무 잠금을 잡기 전에 호출하며, reader는 공개 항목을 읽어 DTO만 구성한다.
    public <T> T readSharedInfo(long tokenId, LongFunction<T> reader) {
        Objects.requireNonNull(reader);
        if (tokenId <= 0) {
            throw new AccessLogException(INVALID_LINK);
        }
        Result<T> result;
        try {
            result = transaction.execute(status -> readAndRecord(tokenId, reader, status));
            if (result.failedAttempt != null) {
                // 조회 트랜잭션 종료 후에만 기록한다. 이전 잠금을 보유한 채 별도 연결로 FK를 검사하지 않는다.
                transaction.executeWithoutResult(status -> repository.saveAndFlush(result.failedAttempt));
            }
        } catch (RuntimeException failure) {
            // 저장·커밋 실패 시 조회 결과와 내부 SQL, 원문이 포함될 수 있는 메시지를 전달하지 않는다.
            throw new AccessLogException(INTERNAL_ERROR);
        }
        // 거부 기록이 먼저 커밋된 뒤 예외를 전달해 상위 요청의 롤백과 분리한다.
        if (result.error != null) {
            throw new AccessLogException(result.error);
        }
        // 기록은 서버에서 공개 항목을 읽은 시점의 이력이다. 커밋 대기 중 만료된 응답은 내보내지 않는다.
        if (!nowUtc().isBefore(result.deadline)) {
            throw new AccessLogException(ACCESS_ENDED);
        }
        return result.value;
    }

    private <T> Result<T> readAndRecord(long tokenId, LongFunction<T> reader, TransactionStatus status) {
        var target = repository.lockTarget(tokenId).orElse(null);
        if (target == null) {
            return new Result<>(null, INVALID_LINK, null, null);
        }
        var now = nowUtc();
        var error = denial(target, now);
        long taskId = target.getTaskId();
        if (error != null) {
            repository.saveAndFlush(new AccessLog(taskId, tokenId, false, now));
            return new Result<>(null, error, null, null);
        }

        var deadline = target.getExpiresAt().isBefore(target.getShareUntil())
                ? target.getExpiresAt() : target.getShareUntil();
        T value = null;
        try {
            value = Objects.requireNonNull(reader.apply(taskId));
        } catch (AccessLogException denied) {
            error = denied.getCode();
        } catch (RuntimeException failure) {
            error = INTERNAL_ERROR;
        }
        // 공유 잠금은 상태 변경만 막는다. 복호화 중에도 토큰과 업무의 기한은 지날 수 있다.
        if (!nowUtc().isBefore(deadline)) {
            error = ACCESS_ENDED;
        }
        if (error != null || status.isRollbackOnly()) {
            status.setRollbackOnly();
            return new Result<>(null, error == null ? INTERNAL_ERROR : error,
                    new AccessLog(taskId, tokenId, false, now), null);
        }
        repository.saveAndFlush(new AccessLog(taskId, tokenId, true, now));
        return new Result<>(value, null, null, deadline);
    }

    private LocalDateTime nowUtc() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    private AccessLogException.Code denial(AccessLogRepository.Target target, LocalDateTime now) {
        // 만료 스케줄러가 아직 동작하지 않았어도 기한 정각부터 접근을 차단한다.
        if (!"ACTIVE".equals(target.getHandoverStatus()) || target.getConnectionValid() != 1
                || target.getExpiresAt() == null || target.getShareUntil() == null || target.getRevokedAt() != null
                || target.getAccessRevokedAt() != null || !now.isBefore(target.getExpiresAt())
                || !now.isBefore(target.getShareUntil())) {
            return ACCESS_ENDED;
        }
        return switch (target.getTaskStatus()) {
            case "ACCEPTED", "IN_PROGRESS", "COMPLETED" -> null;
            case "EXPIRED", "REVOKED" -> ACCESS_ENDED;
            default -> REQUEST_FORBIDDEN;
        };
    }

    @Transactional(readOnly = true)
    public List<AccessLog> history(long taskId) {
        return repository.findAllByHandoverTaskIdOrderByAccessedAtDescIdDesc(taskId);
    }

    @Transactional(readOnly = true)
    public AccessHistory ownerHistory(long ownerId, int page, int size) {
        // 다음 페이지 확인용 한 건만 더 읽고 전체 기록 수를 따로 집계하지 않는다.
        var rows = repository.findOwnerHistory(ownerId, size + 1, (long) page * size);
        var items = rows.stream().limit(size)
                .map(row -> new AccessHistory.Item(row.getHandoverId(), row.getRequestId(), row.getTitle(),
                        row.getAssigneeName(), row.getAccessedAt().atOffset(ZoneOffset.UTC)
                                .atZoneSameInstant(SEOUL).toOffsetDateTime(),
                        row.getSucceeded() != 0))
                .toList();
        return new AccessHistory(items, rows.size() > size);
    }

    private record Result<T>(T value, AccessLogException.Code error, AccessLog failedAttempt, LocalDateTime deadline) {
        @Override
        public String toString() {
            return "AccessResult[redacted]";
        }
    }
}
