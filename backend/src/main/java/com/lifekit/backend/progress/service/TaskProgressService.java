package com.lifekit.backend.progress.service;

import static com.lifekit.backend.progress.dto.WorkResponse.Status.*;
import static com.lifekit.backend.progress.service.ProgressException.Code.*;

import com.lifekit.backend.progress.dto.ProgressRequest;
import com.lifekit.backend.progress.dto.WorkResponse;
import com.lifekit.backend.progress.dto.WorkResponse.Status;
import com.lifekit.backend.progress.repository.TaskProgressRepository;
import com.lifekit.backend.progress.repository.TaskProgressRepository.SavedEntry;
import com.lifekit.backend.progress.repository.TaskProgressRepository.Target;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TaskProgressService {

    private final TaskProgressRepository repository;
    private final ObjectProvider<ProgressIdempotency> idempotency;
    private final ObjectProvider<SharedInfoReader> sharedInfo;
    private final Clock clock;

    public TaskProgressService(TaskProgressRepository repository, ObjectProvider<ProgressIdempotency> idempotency,
                               ObjectProvider<SharedInfoReader> sharedInfo, ObjectProvider<Clock> clocks) {
        this.repository = repository;
        this.idempotency = idempotency;
        this.sharedInfo = sharedInfo;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    // #29에서 검증한 내부 토큰 ID만 사용한다. 연동 전에는 멱등성 검사나 공개 범위 검사를 생략하지 않는다.
    @Transactional
    public WorkResponse write(long verifiedTokenId, String key, ProgressRequest request) {
        if (verifiedTokenId <= 0) {
            throw new ProgressException(INVALID_LINK);
        }
        if (request == null || key == null) {
            throw new ProgressException(INVALID_INPUT);
        }
        UUID uuid = parseKey(key);
        var submission = new Submission(verifiedTokenId, request);
        long recordId = idempotency.getObject().execute(verifiedTokenId, uuid, request,
                submission::checkAccess, submission::insert);
        return submission.response(recordId);
    }

    private static UUID parseKey(String key) {
        try {
            var uuid = UUID.fromString(key);
            if (uuid.toString().equalsIgnoreCase(key)) {
                return uuid;
            }
        } catch (IllegalArgumentException ignored) {
            // 잘못된 헤더 원문은 예외에 포함하지 않는다.
        }
        throw new ProgressException(INVALID_INPUT);
    }

    // 잠금으로 확인한 업무 상태는 이 요청에만 속한다. 재요청에는 insert가 호출되지 않는다.
    private final class Submission {
        private final long tokenId;
        private final ProgressRequest request;
        private Target task;
        private Status status;

        Submission(long tokenId, ProgressRequest request) {
            this.tokenId = tokenId;
            this.request = request;
        }

        void checkAccess() {
            task = repository.lockTarget(tokenId).orElseThrow(() -> new ProgressException(ACCESS_ENDED));
            checkTime();
            status = switch (task.status()) {
                case "ACCEPTED" -> ACCEPTED;
                case "IN_PROGRESS" -> IN_PROGRESS;
                case "COMPLETED" -> COMPLETED;
                case "EXPIRED", "REVOKED" -> throw new ProgressException(ACCESS_ENDED);
                default -> throw new ProgressException(REQUEST_FORBIDDEN);
            };
        }

        // 최초 작성과 멱등 재조회 모두 실제 접근이 끝나는 시각을 응답에 사용한다.
        private LocalDateTime deadline() {
            return task.shareUntil().isBefore(task.tokenExpiresAt()) ? task.shareUntil() : task.tokenExpiresAt();
        }

        private LocalDateTime checkTime() {
            var now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
            if (!now.isBefore(deadline())) {
                throw new ProgressException(ACCESS_ENDED);
            }
            return now;
        }

        long insert() {
            var now = checkTime();
            if (status == COMPLETED) {
                throw new ProgressException(WORK_COMPLETED);
            }
            status = request.type() == ProgressRequest.Type.NOTE ? IN_PROGRESS : COMPLETED;
            return repository.append(task, request, status, now);
        }

        WorkResponse response(long recordId) {
            // 이전 요청의 응답 원문을 재사용하지 않고 현재 상태와 전체 기록을 반환한다.
            var records = repository.records(task.id());
            if (records.stream().noneMatch(row -> row.id() == recordId)) {
                throw new ProgressException(REQUEST_FORBIDDEN);
            }
            checkTime();
            var fields = sharedInfo.getObject().read(tokenId, task.id());
            checkTime();
            return new WorkResponse(task.requestId(), task.title(), status,
                    deadline().atOffset(ZoneOffset.UTC).withOffsetSameInstant(ZoneOffset.ofHours(9)),
                    fields, records.stream().map(SavedEntry::entry).toList());
        }
    }
}
