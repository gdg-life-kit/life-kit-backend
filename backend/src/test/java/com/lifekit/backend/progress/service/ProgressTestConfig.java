package com.lifekit.backend.progress.service;

import com.lifekit.backend.progress.dto.WorkResponse.SharedField;
import java.util.List;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

@TestConfiguration(proxyBeanMethods = false)
class ProgressTestConfig {

    // #40 병합 전 테스트에서만 사용하는 대체 구현. 실제 서비스와 같은 트랜잭션에 참여한다.
    @Bean
    @Primary // #40이 함께 로드돼도 이 테스트의 test_keys 스키마를 사용한다.
    ProgressIdempotency testKeys(JdbcTemplate jdbc, JsonMapper json) {
        return (token, key, input, access, insert) -> {
            String body = json.writeValueAsString(input);
            jdbc.update("""
                    INSERT INTO test_keys (token_id, request_key, body_hash) VALUES (?, ?, UNHEX(SHA2(?, 256)))
                    ON DUPLICATE KEY UPDATE token_id = token_id
                    """, token, key.toString(), body);
            access.run();
            Long previous = jdbc.queryForObject("""
                    SELECT record_id, body_hash = UNHEX(SHA2(?, 256)) AS matches_body FROM test_keys
                    WHERE token_id = ? AND request_key = ? FOR UPDATE
                    """, (rs, row) -> {
                if (!rs.getBoolean("matches_body")) {
                    throw new ProgressException(ProgressException.Code.IDEMPOTENCY_KEY_REUSED);
                }
                return rs.getObject("record_id", Long.class);
            }, body, token, key.toString());
            if (previous != null) {
                return previous;
            }
            long id = insert.getAsLong();
            jdbc.update("UPDATE test_keys SET record_id = ? WHERE token_id = ? AND request_key = ?",
                    id, token, key.toString());
            return id;
        };
    }

    @Bean
    SharedInfoReader testReader() {
        return (token, task) -> task == 3 ? List.of(new SharedField("예시 항목", "가상 값")) : List.of();
    }
}
