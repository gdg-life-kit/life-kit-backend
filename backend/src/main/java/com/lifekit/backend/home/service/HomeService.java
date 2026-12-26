package com.lifekit.backend.home.service;

import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.home.dto.HomeResponse;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import java.util.List;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HomeService {

    private final UserRepository userRepository;
    private final JdbcTemplate jdbcTemplate;
    private final Environment environment;

    public HomeService(
            UserRepository userRepository,
            JdbcTemplate jdbcTemplate,
            Environment environment) {

        this.userRepository = userRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.environment = environment;
    }

    @Transactional(readOnly = true)
    public HomeResponse getHome(String userId) {

        User owner = getOwner(userId);
        Long ownerId = owner.getId();

        boolean lifeInfoReady = hasLifeEntries(ownerId);
        boolean delegateConnected = hasActiveDelegate(ownerId);

        boolean emergencyReady = lifeInfoReady
                && delegateConnected
                && hasExecutableTask(ownerId);

        return new HomeResponse(
                lifeInfoReady,
                delegateConnected,
                emergencyReady,
                getActiveHandoverIds(ownerId),
                getUnreadCount(ownerId));
    }

    private boolean hasLifeEntries(Long ownerId) {

        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                """
                SELECT EXISTS (
                    SELECT 1
                    FROM life_entries
                    WHERE owner_id = ?
                )
                """,
                Boolean.class,
                ownerId));
    }

    private boolean hasActiveDelegate(Long ownerId) {

        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                """
                SELECT EXISTS (
                    SELECT 1
                    FROM delegations d
                    JOIN users u ON d.delegate_id = u.id
                    WHERE d.owner_id = ?
                      AND d.status = 'ACTIVE'
                      AND u.status = 'ACTIVE'
                )
                """,
                Boolean.class,
                ownerId));
    }

    private boolean hasExecutableTask(Long ownerId) {

        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                """
                SELECT EXISTS (
                    SELECT 1
                    FROM task_templates tt
                    JOIN task_share_settings ts
                      ON ts.task_template_id = tt.id
                    JOIN delegation_permissions dp
                      ON dp.task_template_id = tt.id
                    JOIN delegations d
                      ON dp.delegation_id = d.id
                    JOIN users u
                      ON d.delegate_id = u.id
                    WHERE tt.user_id = ?
                      AND d.owner_id = tt.user_id
                      AND tt.deleted_at IS NULL
                      AND d.status = 'ACTIVE'
                      AND u.status = 'ACTIVE'
                      AND dp.revoked_at IS NULL
                      AND ts.share_until > UTC_TIMESTAMP(6)
                      AND EXISTS (
                          SELECT 1
                          FROM task_share_fields sf
                          JOIN life_entries le
                            ON sf.life_entry_id = le.id
                          WHERE sf.share_setting_id = ts.id
                            AND le.owner_id = tt.user_id
                      )
                )
                """,
                Boolean.class,
                ownerId));
    }

    private List<String> getActiveHandoverIds(Long ownerId) {

        if (!tableAvailable("handovers")) {
            return List.of();
        }

        return jdbcTemplate.queryForList(
                """
                SELECT public_id
                FROM handovers
                WHERE owner_id = ?
                  AND status = 'ACTIVE'
                ORDER BY id DESC
                """,
                String.class,
                ownerId);
    }

    private long getUnreadCount(Long ownerId) {

        if (!tableAvailable("notifications")) {
            return 0L;
        }

        Long count = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM notifications
                WHERE user_id = ?
                  AND is_read = FALSE
                """,
                Long.class,
                ownerId);

        return count == null ? 0L : count;
    }

    private boolean tableAvailable(String tableName) {

        Integer count = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name = ?
                """,
                Integer.class,
                tableName);

        if (Integer.valueOf(1).equals(count)) {
            return true;
        }

        String[] profiles = environment.getActiveProfiles();
        if (profiles.length == 1 && "local".equals(profiles[0])) {
            return false;
        }

        throw new AuthException(
                500, "INTERNAL_ERROR", "홈 조회 데이터베이스 설정을 확인해 주세요.");
    }

    private User getOwner(String userId) {

        User user = userRepository.findByPublicId(userId)
                .filter(member -> member.getStatus() == UserStatus.ACTIVE)
                .orElseThrow(() -> new AuthException(
                        401, "AUTH_REQUIRED", "로그인 정보가 유효하지 않습니다."));

        if (user.getAccountType() != AccountType.GENERAL) {
            throw new AuthException(
                    403, "FORBIDDEN", "허용되지 않은 작업입니다.");
        }

        return user;
    }
}
