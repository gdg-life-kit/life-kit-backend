package com.lifekit.backend.auth.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MemberSessionService {

    private final JdbcTemplate jdbcTemplate;

    public MemberSessionService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean isRevoked(String tokenId) {
        Integer count = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM revoked_member_sessions
                WHERE token_id = ?
                """,
                Integer.class,
                tokenId);

        return count != null && count > 0;
    }

    @Transactional
    public void revoke(Jwt jwt) {
        LocalDateTime expiresAt = LocalDateTime.ofInstant(
                jwt.getExpiresAt(), ZoneOffset.UTC);

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        jdbcTemplate.update(
                """
                INSERT INTO revoked_member_sessions
                (token_id, expires_at, revoked_at)
                VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE token_id = token_id
                """,
                jwt.getId(),
                expiresAt,
                now);
    }
}
