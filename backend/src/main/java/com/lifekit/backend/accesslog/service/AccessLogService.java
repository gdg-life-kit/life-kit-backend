package com.lifekit.backend.accesslog.service;

import static com.lifekit.backend.accesslog.service.AccessLogException.Code.*;

import com.lifekit.backend.accesslog.entity.AccessLog;
import com.lifekit.backend.accesslog.repository.AccessLogRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.function.LongFunction;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AccessLogService {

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

    // LINK-03 전용. 호출자는 토큰 원문을 대조한 뒤 내부 ID를 넘긴다. 외부 요청의 숫자 ID를 받지 않는다.
    // 상위 요청이 인계·업무 잠금을 잡기 전에 호출하며, reader는 공개 항목을 읽어 DTO만 구성한다.
    public <T> T readSharedInfo(long tokenId, LongFunction<T> reader) {
        Objects.requireNonNull(reader);
        if (tokenId <= 0) {
            throw new AccessLogException(INVALID_LINK);
        }
        Result<T> result;
        try {
            result = transaction.execute(status -> readAndRecord(tokenId, reader));
        } catch (RuntimeException failure) {
            // 저장·커밋 실패 시 조회 결과와 내부 SQL, 원문이 포함될 수 있는 메시지를 전달하지 않는다.
            throw new AccessLogException(INTERNAL_ERROR);
        }
        // 거부 기록이 먼저 커밋된 뒤 예외를 전달해 상위 요청의 롤백과 분리한다.
        if (result.error != null) {
            throw new AccessLogException(result.error);
        }
        return result.value;
    }

    private <T> Result<T> readAndRecord(long tokenId, LongFunction<T> reader) {
        var target = repository.lockTarget(tokenId).orElse(null);
        if (target == null) {
            return new Result<>(null, INVALID_LINK);
        }
        var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        var error = denial(target, now);
        T value = null;
        if (error == null) {
            try {
                value = Objects.requireNonNull(reader.apply(target.getTaskId()));
            } catch (RuntimeException failure) {
                error = INTERNAL_ERROR;
            }
        }
        repository.saveAndFlush(new AccessLog(target.getTaskId(), tokenId, error == null, now));
        return new Result<>(value, error);
    }

    private AccessLogException.Code denial(AccessLogRepository.Target target, LocalDateTime now) {
        // 만료 스케줄러가 아직 동작하지 않았어도 기한 정각부터 접근을 차단한다.
        if (!"ACTIVE".equals(target.getHandoverStatus()) || target.getRevokedAt() != null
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

    private record Result<T>(T value, AccessLogException.Code error) {}
}
