package com.lifekit.backend.handover.end.service;

import com.lifekit.backend.handover.end.dto.HandoverEndResponse;
import java.util.UUID;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

// 실제 토큰이나 문자 발송 없이 같은 DB 트랜잭션에서 연동 변경과 실패를 검증한다.
@TestConfiguration
class EndTestConfig {

    @Bean
    @org.springframework.context.annotation.Primary
    EndIdempotency idempotency(JdbcTemplate jdbc) {
        return new EndIdempotency() {
            @Override
            public HandoverEndResponse execute(long actor, String id, UUID key,
                                               Supplier<Result> first, LongFunction<HandoverEndResponse> replay) {
                jdbc.update("""
                        INSERT INTO test_keys (actor,resource,request_key) VALUES (?,?,?)
                        ON DUPLICATE KEY UPDATE actor=actor
                        """, actor, id, key.toString());
                Long resultId = jdbc.queryForObject("""
                        SELECT result_id FROM test_keys WHERE actor=? AND resource=? AND request_key=? FOR UPDATE
                        """, Long.class, actor, id, key.toString());
                if (resultId != null) {
                    return replay.apply(resultId);
                }
                Result result = first.get();
                jdbc.update("UPDATE test_keys SET result_id=? WHERE actor=? AND resource=? AND request_key=?",
                        result.handoverId(), actor, id, key.toString());
                return result.response();
            }
        };
    }

    @Bean
    @org.springframework.context.annotation.Primary
    EndLinkRevoker links(JdbcTemplate jdbc) {
        return (id, now) -> jdbc.update("""
                UPDATE test_links l JOIN handover_tasks t ON t.id=l.task_id
                JOIN handover_recipients r ON r.id=t.handover_recipient_id
                SET l.revoked_at=? WHERE r.handover_id=? AND l.revoked_at IS NULL
                """, now, id);
    }

    @Bean
    @org.springframework.context.annotation.Primary
    EndSmsStopper sms(JdbcTemplate jdbc) {
        return (id, now) -> jdbc.update("""
                UPDATE test_sms s JOIN handover_tasks t ON t.id=s.task_id
                JOIN handover_recipients r ON r.id=t.handover_recipient_id
                SET s.stopped_at=? WHERE r.handover_id=? AND s.status IN ('QUEUED','FAILED')
                """, now, id);
    }
}
