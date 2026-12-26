package com.lifekit.backend.expiry.scheduler;

import com.lifekit.backend.expiry.repository.ShareExpiryRepository;
import com.lifekit.backend.expiry.service.ExpiryReminderWriter;
import com.lifekit.backend.expiry.service.ShareExpiryPolicy;
import com.lifekit.backend.expiry.service.ShareExpiryService;
import java.util.List;
import java.util.Optional;
import java.util.function.LongConsumer;
import java.util.function.LongFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class DatabaseShareExpiryProcessor implements ShareExpiryProcessor {

    private static final Logger log = LoggerFactory.getLogger(DatabaseShareExpiryProcessor.class);
    private final ShareExpiryRepository repository;
    private final ShareExpiryService service;
    private final Optional<ExpiryReminderWriter> writer;
    private final TransactionTemplate transaction;
    private final int batchSize;

    public DatabaseShareExpiryProcessor(ShareExpiryRepository repository, ShareExpiryService service,
                                        Optional<ExpiryReminderWriter> writer, PlatformTransactionManager manager,
                                        @Value("${lifekit.expiry.batch-size:100}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("만료 처리 배치 크기는 양수여야 합니다.");
        }
        this.repository = repository;
        this.service = service;
        this.writer = writer;
        this.batchSize = batchSize;
        this.transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public void expireTasks(ShareExpiryPolicy policy) {
        process("expire", cursor -> repository.expiredTaskIds(policy, cursor, batchSize), id -> {
            if (repository.lockActiveHandover(id)) {
                repository.expireIfDue(id, service.currentPolicy().nowUtc());
            }
        });
    }

    @Override
    public void notifyOwners(ShareExpiryPolicy policy) {
        // #27 미연동 시 발송 완료로 기록하지 않는다. 연동 후 다음 실행에서 미처리 건을 다시 찾는다.
        writer.ifPresent(sink -> process("reminder", cursor -> repository.reminderSettingIds(policy, cursor, batchSize),
                id -> notifyIfDue(id, sink)));
    }

    private void notifyIfDue(long id, ExpiryReminderWriter sink) {
        repository.lockReminder(id).ifPresent(task -> {
            var current = service.currentPolicy();
            if (!current.shouldNotify(task.deadline(), task.notifiedAt(), task.deleted(), task.enabled())) {
                return;
            }
            // #31에서 같은 기한의 알림 시각을 초기화해도 동일 이벤트 키를 유지한다.
            String key = "expiry:" + task.taskId() + ":" + task.deadline();
            sink.saveOnce(key, task.ownerId(), task.taskId(), current.reminderMessage(task.deadline()));
            repository.markNotified(id, task.deadline(), current.nowUtc());
        });
    }

    // 처리 후 후보가 사라져도 다음 행을 건너뛰지 않도록 마지막 ID부터 조회한다.
    // 실패한 건만 롤백하고 다음 주기에 처음부터 재탐색한다.
    private void process(String job, LongFunction<List<Long>> page, LongConsumer handle) {
        long cursor = 0;
        while (true) {
            List<Long> ids = page.apply(cursor);
            for (long id : ids) {
                try {
                    transaction.executeWithoutResult(tx -> handle.accept(id));
                } catch (RuntimeException failure) {
                    log.warn("공유 기한 처리 보류 (job={}, id={}, type={})", job, id,
                            failure.getClass().getSimpleName());
                }
            }
            if (ids.size() < batchSize) {
                return;
            }
            cursor = ids.getLast();
        }
    }
}
