package com.lifekit.backend.life.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.auth.service.AuthException;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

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
class LifeEntryTaskSyncTest {

    private static final String LIFE_PATH = "/api/v1/me/life-entries";
    private static final String TASK_PATH = "/api/v1/me/tasks";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private LifeEntryUsageGuard usageGuard;

    private User owner;
    private User delegate;

    private Jwt ownerToken;
    private Jwt delegateToken;

    private String entryId;
    private String delegationId;
    private String taskId;

    @BeforeEach
    void setUp() throws Exception {

        owner = createUser("민지", AccountType.GENERAL);
        delegate = createUser("수진", AccountType.DELEGATE_ONLY);

        ownerToken = jwtTokenService.issue(owner.getPublicId());
        delegateToken = jwtTokenService.issue(delegate.getPublicId());

        String lifeResponse = mockMvc.perform(post(LIFE_PATH)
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

        entryId = JsonPath.read(lifeResponse, "$.entryId");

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

        delegationId = JsonPath.read(invitation, "$.delegationId");

        mockMvc.perform(
                        post("/api/v1/delegations/" + delegationId + "/decision")
                                .header("Authorization", bearer(delegateToken))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                    {"decision": "ACCEPT"}
                    """))
                .andExpect(status().isOk());

        LocalDate shareEndDate =
                LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30);

        String taskResponse = mockMvc.perform(post(TASK_PATH)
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
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        taskId = JsonPath.read(taskResponse, "$.taskId");
    }

    @Test
    void referencedEntryCannotBeDeleted() throws Exception {

        mockMvc.perform(delete(LIFE_PATH + "/" + entryId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ENTRY_REFERENCED"));

        mockMvc.perform(get(LIFE_PATH)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].entryId").value(entryId))
                .andExpect(jsonPath("$.items[0].value").value("주방 서랍"));
    }

    @Test
    void updatingReferencedEntryIncreasesSettingsVersion()
            throws Exception {

        Long previousVersion = getSettingsVersion();

        mockMvc.perform(put(LIFE_PATH + "/" + entryId)
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                {
                  "category": "PET",
                  "label": "사료 위치",
                  "value": "거실 선반"
                }
                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.value").value("거실 선반"));

        assertThat(getSettingsVersion()).isEqualTo(previousVersion + 1);
    }

    @Test
    void sharedEntryUpdateIsRejectedWithoutChangingData()
            throws Exception {

        Long previousVersion = getSettingsVersion();

        doThrow(new AuthException(
                409, "ENTRY_IN_USE", "현재 공유 중인 항목입니다."))
                .when(usageGuard)
                .assertNotShared(anyLong());

        mockMvc.perform(put(LIFE_PATH + "/" + entryId)
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                {
                  "category": "PET",
                  "label": "변경된 이름",
                  "value": "변경된 내용"
                }
                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ENTRY_IN_USE"));

        mockMvc.perform(get(LIFE_PATH)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].label").value("사료 위치"))
                .andExpect(jsonPath("$.items[0].value").value("주방 서랍"));

        assertThat(getSettingsVersion()).isEqualTo(previousVersion);
    }

    @Test
    void entryCanBeDeletedAfterTaskIsDeleted() throws Exception {

        mockMvc.perform(delete(TASK_PATH + "/" + taskId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete(LIFE_PATH + "/" + entryId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isNoContent());

        mockMvc.perform(get(LIFE_PATH)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    private Long getSettingsVersion() {

        return jdbcTemplate.queryForObject(
                "SELECT settings_version FROM delegations WHERE public_id = ?",
                Long.class,
                delegationId);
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
