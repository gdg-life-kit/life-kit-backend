package com.lifekit.backend.sms.service;

import com.lifekit.backend.sms.entity.SmsMessage;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import java.time.LocalDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional(propagation = Propagation.MANDATORY)
class SmsTaskLinks {

    private final TaskAccessTokenService tokens;
    private final JdbcTemplate jdbc;

    SmsTaskLinks(TaskAccessTokenService tokens, JdbcTemplate jdbc) {
        this.tokens = tokens;
        this.jdbc = jdbc;
    }

    IssuedToken issue(SmsMessage message, int attempt, LocalDateTime shareUntil) {
        var token = tokens.issue(message.getHandoverTaskId(), shareUntil);
        var access = tokens.resolve(token.forDelivery());
        message.bindToken(attempt, access.tokenId());
        return token;
    }

    void revoke(SmsMessage message, LocalDateTime now) {
        // 발급 전에 중단된 선점에는 연결된 토큰이 없다. 다른 경로에서 재발급한 링크는 건드리지 않는다.
        if (message.getAccessTokenId() != null) {
            jdbc.update("""
                    UPDATE task_access_tokens SET revoked_at = ?
                    WHERE id = ? AND handover_task_id = ? AND revoked_at IS NULL
                    """, now, message.getAccessTokenId(), message.getHandoverTaskId());
        }
    }
}
