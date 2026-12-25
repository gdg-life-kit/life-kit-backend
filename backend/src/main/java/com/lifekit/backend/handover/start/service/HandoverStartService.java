package com.lifekit.backend.handover.start.service;

import static com.lifekit.backend.handover.start.service.StartException.Code.*;

import com.lifekit.backend.handover.start.dto.StartInput;
import com.lifekit.backend.handover.start.dto.Started;
import com.lifekit.backend.handover.start.repository.StartRepository;
import com.lifekit.backend.handover.start.repository.StartSourceRepository;
import com.lifekit.backend.handover.start.repository.StartSourceRepository.Link;
import com.lifekit.backend.handover.start.repository.StartSourceRepository.SourceField;
import com.lifekit.backend.handover.start.repository.StartSourceRepository.Task;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class HandoverStartService {

    private final StartSourceRepository sources;
    private final StartRepository repository;
    // 선행 기능이 없는 환경에서도 앱은 기동하되, 필수 연동을 생략한 채 인계를 생성하지 않는다.
    private final ObjectProvider<StartRateLimiter> limits;
    private final ObjectProvider<StartIdempotency> idempotency;
    private final ObjectProvider<TaskSmsQueue> queue;
    private final ObjectProvider<SnapshotCipher> cipher;
    private final ObjectProvider<Clock> clocks;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Started start(long memberId, String delegationId, String key, StartInput input) {
        if (memberId <= 0) {
            throw new StartException(AUTH_REQUIRED);
        }
        if (!StartInput.validId(delegationId) || input == null) {
            throw new StartException(INVALID_INPUT);
        }
        UUID uuid = parseKey(key);
        try {
            limits.getObject().check(memberId);
            return idempotency.getObject().execute(memberId, delegationId, uuid, input,
                    () -> create(authorized(memberId, delegationId), input),
                    id -> replay(authorized(memberId, delegationId), id));
        } catch (StartException e) {
            throw e;
        } catch (RuntimeException e) {
            // SQL과 외부 어댑터 예외에는 연락처나 생활 정보가 포함될 수 있다.
            throw new StartException(INTERNAL_ERROR);
        }
    }

    private UUID parseKey(String key) {
        if (key != null && key.length() == 36) {
            try {
                UUID uuid = UUID.fromString(key);
                if (uuid.toString().equalsIgnoreCase(key)) {
                    return uuid;
                }
            } catch (IllegalArgumentException ignored) {
                // UUID 파서의 오류 메시지에 포함된 요청 키를 노출하지 않는다.
            }
        }
        throw new StartException(INVALID_INPUT);
    }

    private Link authorized(long memberId, String delegationId) {
        // HAND-02는 최초 요청과 멱등 재시도 모두 연결을 잠근 뒤 인증 완료 여부를 확인한다.
        // 수락만 한 PENDING_VERIFICATION에는 인계 생성과 기존 결과 조회를 모두 허용하지 않는다.
        Link link = sources.lockLink(delegationId).orElseThrow(() -> new StartException(NOT_FOUND));
        if (link.delegateId() != memberId || link.ownerId() == memberId || !"ACTIVE".equals(link.status())) {
            throw new StartException(TASK_NOT_ALLOWED);
        }
        return link;
    }

    private Started replay(Link link, long id) {
        String publicId = repository.activeResult(id, link)
                .orElseThrow(() -> new StartException(TASK_NOT_ALLOWED));
        return new Started(publicId, Started.Status.ACTIVE, repository.initialRequests(id));
    }

    private StartIdempotency.Result create(Link link, StartInput input) {
        repository.lockParticipants(link);
        if (repository.active(link.ownerId())) {
            throw new StartException(HANDOVER_ACTIVE);
        }
        if (link.version() != input.settingsVersion()) {
            throw new StartException(SETTINGS_CHANGED);
        }
        var byId = sources.lockTasks(link, input.taskIds()).stream()
                .collect(Collectors.toMap(Task::publicId, task -> task));
        if (byId.size() != input.taskIds().size() || !byId.keySet().containsAll(input.taskIds())) {
            throw new StartException(TASK_NOT_ALLOWED);
        }
        // DB 잠금은 내부 ID 순서로 획득하고, 저장과 응답은 사용자가 선택한 순서를 따른다.
        List<Task> tasks = input.taskIds().stream().map(byId::get).toList();
        var fields = sources.lockFields(tasks.stream().map(Task::id).toList());
        for (SourceField field : fields) {
            if (field.ownerId() != link.ownerId() || !StartInput.validId(field.publicId())) {
                throw new StartException(TASK_NOT_ALLOWED);
            }
        }
        LocalDateTime now = checkDeadlines(tasks);
        String publicId = "ho_" + UUID.randomUUID();
        long id = insertHandover(link, publicId, now);
        var grouped = fields.stream().collect(Collectors.groupingBy(SourceField::taskId));
        var recipients = new HashMap<Long, Long>();
        var requests = new ArrayList<Started.Request>();
        var deliveries = new LinkedHashMap<Long, String>();
        for (Task task : tasks) {
            if (task.phone() == null || task.phone().isBlank()) {
                throw new StartException(INTERNAL_ERROR);
            }
            long recipient = recipients.computeIfAbsent(task.contactId(), ignored -> repository.recipient(id, task, now));
            String requestId = "rq_" + UUID.randomUUID();
            long taskId = repository.request(recipient, requestId, task, now);
            for (SourceField field : grouped.getOrDefault(task.id(), List.of())) {
                // 같은 생활 정보라도 업무마다 별도 암호화 문맥을 부여한다.
                String uid = UUID.randomUUID().toString();
                var encrypted = cipher.getObject().reencrypt(taskId, field, uid);
                repository.snapshot(taskId, field.entryId(), uid, encrypted);
            }
            requests.add(Started.Request.initial(requestId, task.title(), task.name(), task.until()));
            deliveries.put(taskId, task.phone());
        }
        // 담당자 사본만 공유한다. 문자 예약과 이후 재시도는 업무 단위다.
        deliveries.forEach(queue.getObject()::enqueue);
        checkDeadlines(tasks);
        return new StartIdempotency.Result(id, new Started(publicId, Started.Status.ACTIVE, requests));
    }

    private long insertHandover(Link link, String publicId, LocalDateTime now) {
        try {
            return repository.create(link, publicId, now);
        } catch (DuplicateKeyException e) {
            // 동일한 잠금 규약을 사용하지 않는 다른 생성 경로에도 소유자 유니크 제약을 유지한다.
            if (repository.active(link.ownerId())) {
                throw new StartException(HANDOVER_ACTIVE);
            }
            throw e;
        }
    }

    private LocalDateTime checkDeadlines(List<Task> tasks) {
        var now = LocalDateTime.ofInstant(clocks.getIfAvailable(Clock::systemUTC).instant(), ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.MICROS);
        if (tasks.stream().anyMatch(task -> task.until() == null || !now.isBefore(task.until()))) {
            throw new StartException(SHARE_DATE_PASSED);
        }
        return now;
    }
}
