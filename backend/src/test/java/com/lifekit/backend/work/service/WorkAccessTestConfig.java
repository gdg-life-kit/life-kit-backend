package com.lifekit.backend.work.service;

import java.util.function.LongFunction;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// #44 병합 전에는 테스트 DB에서만 토큰 식별과 열람 성공 기록을 대체한다.
@TestConfiguration
class WorkAccessTestConfig {
    @Bean
    WorkAccess workAccess(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        return new WorkAccess() {
            @Override
            public <T> T readSharedInfo(long tokenId, LongFunction<T> reader) {
                return new TransactionTemplate(manager).execute(tx -> {
                    var ids = jdbc.queryForList("SELECT handover_task_id FROM task_access_tokens WHERE id=?",
                            Long.class, tokenId);
                    if (ids.isEmpty()) {
                        throw new WorkException(WorkException.Code.INVALID_LINK);
                    }
                    T result = reader.apply(ids.getFirst());
                    jdbc.update("INSERT INTO test_reads VALUES (?)", tokenId);
                    return result;
                });
            }
        };
    }
}
