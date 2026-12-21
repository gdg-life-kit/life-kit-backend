package com.lifekit.backend.handover.start.service;

import static com.lifekit.backend.handover.start.service.StartException.Code.IDEMPOTENCY_KEY_REUSED;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

@TestConfiguration
class StartTestConfig {

    @Bean
    TaskSmsQueue queue(JdbcTemplate jdbc) {
        return (id, phone) -> jdbc.update("INSERT INTO test_sms VALUES (?, ?, 'QUEUED')", id, phone);
    }

    @Bean
    SnapshotCipher cipher() {
        return (owner, field, uid) -> {
            if (field.valueCiphertext() == null) {
                throw new IllegalStateException("invalid source");
            }
            return new SnapshotCipher.Encrypted("label-" + uid, "value-" + uid);
        };
    }

    @Bean
    StartIdempotency idempotency(JdbcTemplate jdbc, JsonMapper json) {
        // 테스트 전용 키 선점 대역이다. 실제 키 보호와 만료 정책은 #40이 담당한다.
        return (actor, resource, key, input, first, replay) -> {
            String body = json.writeValueAsString(input);
            jdbc.update("""
                    INSERT INTO test_keys (actor, resource_id, request_key, body) VALUES (?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE actor = actor
                    """, actor, resource, key.toString(), body);
            var row = jdbc.queryForMap("""
                    SELECT body, result_id FROM test_keys
                    WHERE actor = ? AND resource_id = ? AND request_key = ? FOR UPDATE
                    """, actor, resource, key.toString());
            if (row.get("result_id") instanceof Number id) {
                var response = replay.apply(id.longValue());
                if (!body.equals(row.get("body"))) {
                    throw new StartException(IDEMPOTENCY_KEY_REUSED);
                }
                return response;
            }
            var result = first.get();
            jdbc.update("""
                    UPDATE test_keys SET result_id = ?
                    WHERE actor = ? AND resource_id = ? AND request_key = ?
                    """, result.handoverId(), actor, resource, key.toString());
            return result.response();
        };
    }
}
