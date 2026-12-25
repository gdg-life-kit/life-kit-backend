package com.lifekit.backend.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "AUTH_OTP_SECRET=test-only-secret-for-phone-verification",
        "LIFE_KIT_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(
        named = "TEST_DB_URL",
        matches = "jdbc:mysql://[^/]+/life_kit_test(?:\\?.*)?")
class MemberSessionServiceTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private User user;
    private Jwt tokenA;
    private Jwt tokenB;

    @Test
    void logoutRevokesOnlyCurrentSession() throws Exception {
        String phone = "010" + ThreadLocalRandom.current()
                .nextInt(10000000, 100000000);

        user = userRepository.saveAndFlush(new User(
                "테스트회원",
                phone,
                "test-password-hash",
                AccountType.GENERAL,
                LocalDateTime.now(ZoneOffset.UTC)));

        tokenA = jwtTokenService.issue(user.getPublicId());
        tokenB = jwtTokenService.issue(user.getPublicId());

        assertThat(tokenA.getId()).isNotEqualTo(tokenB.getId());

        mockMvc.perform(get("/api/v1/me")
                        .header("Authorization", bearer(tokenA)))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/me")
                        .header("Authorization", bearer(tokenB)))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/auth/session")
                        .header("Authorization", bearer(tokenA)))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/me")
                        .header("Authorization", bearer(tokenA)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));

        mockMvc.perform(get("/api/v1/me")
                        .header("Authorization", bearer(tokenB)))
                .andExpect(status().isOk());

        jdbcTemplate.update(
                "UPDATE users SET status = 'WITHDRAWN' WHERE id = ?",
                user.getId());

        mockMvc.perform(get("/api/v1/me")
                        .header("Authorization", bearer(tokenB)))
                .andExpect(status().isUnauthorized());
    }

    private String bearer(Jwt token) {
        return "Bearer " + token.getTokenValue();
    }

    @AfterEach
    void cleanUp() {
        if (tokenA != null) {
            jdbcTemplate.update(
                    "DELETE FROM revoked_member_sessions WHERE token_id = ?",
                    tokenA.getId());
        }

        if (tokenB != null) {
            jdbcTemplate.update(
                    "DELETE FROM revoked_member_sessions WHERE token_id = ?",
                    tokenB.getId());
        }

        if (user != null) {
            userRepository.deleteById(user.getId());
        }
    }
}
