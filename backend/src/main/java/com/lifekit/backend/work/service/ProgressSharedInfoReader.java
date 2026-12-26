package com.lifekit.backend.work.service;

import static com.lifekit.backend.progress.service.ProgressException.Code.ACCESS_ENDED;
import static com.lifekit.backend.progress.service.ProgressException.Code.REQUEST_FORBIDDEN;

import com.lifekit.backend.progress.dto.WorkResponse.SharedField;
import com.lifekit.backend.progress.service.ProgressException;
import com.lifekit.backend.progress.service.SharedInfoReader;
import com.lifekit.backend.work.repository.TaskWorkRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Fallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Fallback // #50 단독 테스트에서 명시한 조회 대역을 우선한다.
public class ProgressSharedInfoReader implements SharedInfoReader {

    private final TaskWorkRepository work;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<SnapshotDecryptor> decryptors;
    private final Clock clock;

    public ProgressSharedInfoReader(TaskWorkRepository work, JdbcTemplate jdbc,
                                    ObjectProvider<SnapshotDecryptor> decryptors, ObjectProvider<Clock> clocks) {
        this.work = work;
        this.jdbc = jdbc;
        this.decryptors = decryptors;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    // LINK-04는 이미 업무를 잠갔다. LINK-03의 독립 트랜잭션을 호출하면 자기 잠금을 기다리게 된다.
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<SharedField> read(long tokenId, long handoverTaskId) {
        var target = work.lockTarget(tokenId, handoverTaskId)
                .orElseThrow(() -> new ProgressException(ACCESS_ENDED));
        var deadline = target.shareUntil().isBefore(target.tokenExpiresAt())
                ? target.shareUntil() : target.tokenExpiresAt();
        checkTime(deadline);
        switch (target.status()) {
            case "ACCEPTED", "IN_PROGRESS", "COMPLETED" -> { }
            case "EXPIRED", "REVOKED" -> throw new ProgressException(ACCESS_ENDED);
            default -> throw new ProgressException(REQUEST_FORBIDDEN);
        }

        // 공개 사본이 없을 때만 빈 목록을 허용한다. 누락된 복호화 구현이나 일부 항목 실패는 그대로 롤백한다.
        var snapshots = work.snapshots(handoverTaskId);
        List<SharedField> fields = List.of();
        if (!snapshots.isEmpty()) {
            var decryptor = decryptors.getObject();
            fields = snapshots.stream().map(decryptor::decrypt)
                    .map(field -> new SharedField(field.label(), field.value())).toList();
        }

        // 같은 키로 기존 진행 기록을 조회해도 사본을 다시 제공한 요청은 별도의 열람이다.
        int saved = jdbc.update("""
                INSERT INTO access_logs (handover_task_id, access_token_id, action, success, accessed_at)
                VALUES (?, ?, 'READ_SHARED_INFO', TRUE, ?)
                """, handoverTaskId, tokenId, checkTime(deadline));
        if (saved != 1) {
            throw new IllegalStateException("Shared information access was not recorded");
        }
        return fields;
    }

    private LocalDateTime checkTime(LocalDateTime deadline) {
        var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
        if (!now.isBefore(deadline)) {
            throw new ProgressException(ACCESS_ENDED);
        }
        return now;
    }
}
