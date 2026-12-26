package com.lifekit.backend.task.service;

import com.lifekit.backend.auth.service.AuthException;
import java.util.List;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class TaskUsageGuard {

    private final JdbcTemplate jdbcTemplate;
    private final Environment environment;

    public TaskUsageGuard(
            JdbcTemplate jdbcTemplate,
            Environment environment) {

        this.jdbcTemplate = jdbcTemplate;
        this.environment = environment;
    }

    public void assertNotInUse(Long taskTemplateId) {

        Integer tableCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name IN (
                      'handovers',
                      'handover_recipients',
                      'handover_tasks'
                  )
                """,
                Integer.class);

        String[] activeProfiles = environment.getActiveProfiles();

        boolean localOnly = activeProfiles.length == 1
                && "local".equals(activeProfiles[0]);

        if (Integer.valueOf(0).equals(tableCount) && localOnly) {
            return;
        }

        if (!Integer.valueOf(3).equals(tableCount)) {
            throw new AuthException(
                    500, "INTERNAL_ERROR", "인계 데이터베이스 설정을 확인해 주세요.");
        }

        List<Long> activeTasks = jdbcTemplate.query(
                """
                SELECT ht.id
                FROM handover_tasks ht
                JOIN handover_recipients hr
                  ON ht.handover_recipient_id = hr.id
                JOIN handovers h
                  ON hr.handover_id = h.id
                WHERE ht.task_template_id = ?
                  AND h.status = 'ACTIVE'
                LIMIT 1
                FOR UPDATE
                """,
                (result, rowNum) -> result.getLong("id"),
                taskTemplateId);

        if (!activeTasks.isEmpty()) {
            throw new AuthException(
                    409, "TASK_IN_USE", "인계가 진행 중인 업무입니다.");
        }
    }
}
