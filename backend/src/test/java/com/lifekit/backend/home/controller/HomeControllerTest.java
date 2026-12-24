package com.lifekit.backend.home.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.auth.service.JwtTokenService;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "AUTH_OTP_SECRET=test-only-secret-for-phone-verification",
        "LIFE_KIT_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "LIFE_KIT_DATA_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(
        named = "TEST_DB_URL",
        matches = "jdbc:mysql://[^/]+/life_kit_test(?:\\?.*)?")
class HomeControllerTest {

    private static final String PATH = "/api/v1/me/home";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private User owner;
    private User delegate;

    private Jwt ownerToken;
    private Jwt delegateToken;

    @BeforeEach
    void setUp() {

        owner = createUser("민지", AccountType.GENERAL);
        delegate = createUser("수진", AccountType.DELEGATE_ONLY);

        ownerToken = jwtTokenService.issue(owner.getPublicId());
        delegateToken = jwtTokenService.issue(delegate.getPublicId());
        // 기존 연결 완료 시나리오는 유효한 AUTH-05 선인증을 전제로 한다.
        jdbcTemplate.update("""
                INSERT INTO phone_verifications (challenge_id,phone_number,purpose,send_window_started_at,
                  expires_at,created_at,updated_at,verified_at,consumed_at,bound_user_id)
                VALUES (UUID(),?,'DELEGATE_AUTH',UTC_TIMESTAMP(),UTC_TIMESTAMP()+INTERVAL 3 MINUTE,
                  UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP(),?)
                """, delegate.getPhoneNumber(), delegate.getId());
    }

    @Test
    void readinessChangesAsSettingsAreCompleted() throws Exception {

        getHome()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lifeInfoReady").value(false))
                .andExpect(jsonPath("$.delegateConnected").value(false))
                .andExpect(jsonPath("$.emergencyReady").value(false))
                .andExpect(jsonPath("$.activeHandoverIds").isEmpty())
                .andExpect(jsonPath("$.unreadCount").value(0));

        String lifeResponse = mockMvc.perform(post("/api/v1/me/life-entries")
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                {
                  "category": "PET",
                  "label": "사료 위치",
                  "value": "주방 서랍"
                }
                """))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String entryId = JsonPath.read(lifeResponse, "$.entryId");

        getHome()
                .andExpect(jsonPath("$.lifeInfoReady").value(true))
                .andExpect(jsonPath("$.delegateConnected").value(false))
                .andExpect(jsonPath("$.emergencyReady").value(false));

        String invitation = mockMvc.perform(post("/api/v1/delegations")
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                {
                  "name": "수진",
                  "phone": "%s"
                }
                """.formatted(delegate.getPhoneNumber())))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String delegationId = JsonPath.read(invitation, "$.delegationId");

        mockMvc.perform(
                        post("/api/v1/delegations/" + delegationId + "/decision")
                                .header("Authorization", bearer(delegateToken))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                    {"decision": "ACCEPT"}
                    """))
                .andExpect(status().isOk());

        getHome()
                .andExpect(jsonPath("$.delegateConnected").value(true))
                .andExpect(jsonPath("$.emergencyReady").value(false));

        LocalDate shareEndDate =
                LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30);

        mockMvc.perform(post("/api/v1/me/tasks")
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                {
                  "category": "PET",
                  "title": "고양이 돌봄",
                  "assigneeName": "지훈",
                  "assigneePhone": "01000000003",
                  "sharedEntryIds": ["%s"],
                  "allowDelegate": true,
                  "shareEndDate": "%s"
                }
                """.formatted(entryId, shareEndDate)))
                .andExpect(status().isCreated());

        getHome()
                .andExpect(jsonPath("$.lifeInfoReady").value(true))
                .andExpect(jsonPath("$.delegateConnected").value(true))
                .andExpect(jsonPath("$.emergencyReady").value(true));

        jdbcTemplate.update(
                """
                UPDATE task_share_settings ts
                JOIN task_templates tt ON ts.task_template_id = tt.id
                SET ts.share_until = ?
                WHERE tt.user_id = ?
                """,
                LocalDateTime.now(ZoneOffset.UTC).minusDays(1),
                owner.getId());

        getHome()
                .andExpect(jsonPath("$.emergencyReady").value(false));
    }

    @Test
    void onlyAuthenticatedGeneralMembersCanReadHome()
            throws Exception {

        mockMvc.perform(get(PATH))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get(PATH)
                        .header("Authorization", bearer(delegateToken)))
                .andExpect(status().isForbidden());
    }

    private ResultActions getHome() throws Exception {

        return mockMvc.perform(get(PATH)
                .header("Authorization", bearer(ownerToken)));
    }

    private User createUser(String name, AccountType accountType) {

        String phone = "010" + ThreadLocalRandom.current()
                .nextInt(10000000, 100000000);

        String passwordHash = accountType == AccountType.GENERAL
                ? "test-password-hash"
                : null;

        return userRepository.saveAndFlush(new User(
                name,
                phone,
                passwordHash,
                accountType,
                LocalDateTime.now(ZoneOffset.UTC)));
    }

    private String bearer(Jwt token) {
        return "Bearer " + token.getTokenValue();
    }

    @AfterEach
    void cleanUp() {
        if (delegate != null) {
            jdbcTemplate.update("DELETE FROM phone_verifications WHERE bound_user_id = ?", delegate.getId());
        }
        if (owner != null) {
            jdbcTemplate.update("DELETE FROM notifications WHERE delegation_id IN (SELECT id FROM delegations WHERE owner_id = ?)", owner.getId());
        }

        if (owner != null) {
            Long userId = owner.getId();

            jdbcTemplate.update(
                    """
                    DELETE FROM delegation_permissions
                    WHERE task_template_id IN (
                        SELECT id FROM task_templates WHERE user_id = ?
                    )
                    """,
                    userId);

            jdbcTemplate.update(
                    """
                    DELETE FROM task_share_fields
                    WHERE share_setting_id IN (
                        SELECT ts.id
                        FROM task_share_settings ts
                        JOIN task_templates tt
                          ON ts.task_template_id = tt.id
                        WHERE tt.user_id = ?
                    )
                    """,
                    userId);

            jdbcTemplate.update(
                    """
                    DELETE FROM task_share_settings
                    WHERE task_template_id IN (
                        SELECT id FROM task_templates WHERE user_id = ?
                    )
                    """,
                    userId);

            jdbcTemplate.update(
                    "DELETE FROM task_templates WHERE user_id = ?", userId);

            jdbcTemplate.update(
                    "DELETE FROM contacts WHERE user_id = ?", userId);

            jdbcTemplate.update(
                    "DELETE FROM delegations WHERE owner_id = ?", userId);

            jdbcTemplate.update(
                    "DELETE FROM life_entries WHERE owner_id = ?", userId);

            userRepository.deleteById(userId);
        }

        if (delegate != null) {
            userRepository.deleteById(delegate.getId());
        }
    }
}
