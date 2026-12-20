package com.lifekit.backend.work.service;

import static com.lifekit.backend.work.service.WorkException.Code.*;

import com.lifekit.backend.work.dto.WorkResponse;
import com.lifekit.backend.work.dto.WorkResponse.Status;
import com.lifekit.backend.work.repository.TaskWorkRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TaskWorkService {

    private final TaskWorkRepository repository;
    private final ObjectProvider<WorkAccess> access;
    private final ObjectProvider<SnapshotDecryptor> decryptors;
    private final ObjectProvider<Clock> clocks;

    // 토큰 원문 대조를 마친 서버 내부 ID만 받는다. #44보다 먼저 업무 잠금을 잡지 않는다.
    public WorkResponse read(long tokenId) {
        if (tokenId <= 0) {
            throw new WorkException(INVALID_LINK);
        }
        try {
            // 실제 열람 기록 또는 복호화 구현이 없으면 대체 경로 없이 조회를 차단한다.
            var result = access.getObject().readSharedInfo(tokenId, taskId -> load(tokenId, taskId));
            checkDeadline(result.deadline());
            return result.response();
        } catch (WorkException e) {
            throw e;
        } catch (RuntimeException e) {
            // DB 및 복호화 예외 메시지에 포함될 수 있는 민감 정보를 전달하지 않는다.
            throw new WorkException(INTERNAL_ERROR);
        }
    }

    private ReadResult load(long tokenId, long taskId) {
        var task = repository.lockTarget(tokenId, taskId).orElseThrow(() -> new WorkException(ACCESS_ENDED));
        var deadline = task.shareUntil().isBefore(task.tokenExpiresAt()) ? task.shareUntil() : task.tokenExpiresAt();
        checkDeadline(deadline);
        var status = switch (task.status()) {
            case "ACCEPTED", "IN_PROGRESS", "COMPLETED" -> Status.valueOf(task.status());
            case "REVOKED", "EXPIRED" -> throw new WorkException(ACCESS_ENDED);
            default -> throw new WorkException(REQUEST_FORBIDDEN);
        };
        if (!task.requestId().matches("[A-Za-z0-9_-]{1,64}") || task.title().isBlank()
                || task.title().codePointCount(0, task.title().length()) > 50) {
            throw new WorkException(INTERNAL_ERROR);
        }

        var decryptor = decryptors.getObject();
        var fields = repository.snapshots(taskId).stream().map(decryptor::decrypt).toList();
        var expiresAt = task.shareUntil().atOffset(ZoneOffset.UTC)
                .atZoneSameInstant(ZoneId.of("Asia/Seoul")).toOffsetDateTime();
        var response = new WorkResponse(task.requestId(), task.title(), status, expiresAt,
                fields, repository.records(taskId));
        // 복호화 중 만료되면 열람 성공으로 기록하기 전에 차단한다. 커밋 대기 후에도 재검사한다.
        checkDeadline(deadline);
        return new ReadResult(response, deadline);
    }

    private void checkDeadline(LocalDateTime deadline) {
        var clock = clocks.getIfAvailable(Clock::systemUTC);
        if (!clock.instant().isBefore(deadline.toInstant(ZoneOffset.UTC))) {
            throw new WorkException(ACCESS_ENDED);
        }
    }

    private record ReadResult(WorkResponse response, LocalDateTime deadline) {}
}
