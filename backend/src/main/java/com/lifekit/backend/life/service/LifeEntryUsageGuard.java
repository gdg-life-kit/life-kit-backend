
package com.lifekit.backend.life.service;

import com.lifekit.backend.auth.service.AuthException;
import java.util.List;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class LifeEntryUsageGuard {

    private final JdbcTemplate jdbcTemplate;
    private final Environment environment;

    public LifeEntryUsageGuard(
            JdbcTemplate jdbcTemplate,
            Environment environment) {

        this.jdbcTemplate = jdbcTemplate;
        this.environment = environment;
    }

    boolean isShared(Long lifeEntryId) {
        Integer tableCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name IN (
                      'handovers',
                      'handover_recipients',
                      'handover_tasks',
                      'handover_task_fields'
                  )
                """,
                Integer.class);

        if (Integer.valueOf(0).equals(tableCount) && isLocalOnly()) {
            return false;
        }

        if (!Integer.valueOf(4).equals(tableCount)) {
            throw new AuthException(
                    500, "INTERNAL_ERROR", "인계 데이터베이스 설정을 확인해 주세요.");
        }

        List<Long> sharedEntries = jdbcTemplate.query(
                """
                SELECT htf.id
                FROM handover_task_fields htf
                JOIN handover_tasks ht
                  ON htf.handover_task_id = ht.id
                JOIN handover_recipients hr
                  ON ht.handover_recipient_id = hr.id
                JOIN handovers h
                  ON hr.handover_id = h.id
                WHERE htf.life_entry_id = ?
                  AND h.status = 'ACTIVE'
                LIMIT 1
                FOR UPDATE
                """,
                (result, rowNum) -> result.getLong("id"),
                lifeEntryId);

        return !sharedEntries.isEmpty();
    }

    public void assertNotShared(Long lifeEntryId) {
        if (isShared(lifeEntryId)) {
            throw new AuthException(
                    409, "ENTRY_IN_USE", "현재 공유 중인 항목입니다.");
        }
    }

    private boolean isLocalOnly() {
        String[] activeProfiles = environment.getActiveProfiles();

        return activeProfiles.length == 1
                && "local".equals(activeProfiles[0]);
    }
}
