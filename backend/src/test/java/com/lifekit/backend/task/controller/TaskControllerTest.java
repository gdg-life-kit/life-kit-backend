package com.lifekit.backend.task.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
class TaskControllerTest {

    private static final String PATH = "/api/v1/me/tasks";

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
    private User outsider;

    private Jwt ownerToken;
    private Jwt delegateToken;
    private Jwt outsiderToken;

    private String entryId;
    private String outsiderEntryId;

    @BeforeEach
    void setUp() throws Exception {

        owner = createUser("민지", AccountType.GENERAL);
        delegate = createUser("수진", AccountType.DELEGATE_ONLY);
        outsider = createUser("지훈", AccountType.GENERAL);

        ownerToken = jwtTokenService.issue(owner.getPublicId());
        delegateToken = jwtTokenService.issue(delegate.getPublicId());
        outsiderToken = jwtTokenService.issue(outsider.getPublicId());

        entryId = createLifeEntry(ownerToken);
        outsiderEntryId = createLifeEntry(outsiderToken);
    }

    @Test
    void taskLifecycle() throws Exception {

        mockMvc.perform(get(PATH))
                .andExpect(status().isUnauthorized());

        String response = createTask(ownerToken, entryId, false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.title").value("고양이 돌봄"))
                .andExpect(jsonPath("$.allowDelegate").value(false))
                .andExpect(jsonPath("$.sharedEntryIds[0]").value(entryId))
                .andReturn()
                .getResponse()
                .getContentAsString();

        String taskId = JsonPath.read(response, "$.taskId");

        mockMvc.perform(get(PATH)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].taskId").value(taskId));

        mockMvc.perform(put(PATH + "/" + taskId)
                        .header("Authorization", bearer(outsiderToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(taskBody(entryId, false, "수정된 업무")))
                .andExpect(status().isNotFound());

        mockMvc.perform(put(PATH + "/" + taskId)
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(taskBody(entryId, false, "수정된 업무")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("수정된 업무"));

        mockMvc.perform(delete(PATH + "/" + taskId)
                        .header("Authorization", bearer(outsiderToken)))
                .andExpect(status().isNotFound());

        mockMvc.perform(delete(PATH + "/" + taskId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isNoContent());

        mockMvc.perform(get(PATH)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());

        Integer deletedCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM task_templates
                WHERE public_id = ?
                  AND deleted_at IS NOT NULL
                """,
                Integer.class,
                taskId);

        assertThat(deletedCount).isEqualTo(1);
    }

    @Test
    void cannotShareAnotherMembersEntry() throws Exception {

        createTask(ownerToken, outsiderEntryId, false)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    void delegateOnlyMemberCannotManageTasks() throws Exception {

        mockMvc.perform(get(PATH)
                        .header("Authorization", bearer(delegateToken)))
                .andExpect(status().isForbidden());
    }

    @Test
    void delegatePermissionRequiresActiveDelegation() throws Exception {

        createTask(ownerToken, entryId, true)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NO_ACTIVE_DELEGATE"));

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

        assertThat(settingsVersion(delegationId)).isEqualTo(1L);

        String response = createTask(ownerToken, entryId, true)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.allowDelegate").value(true))
                .andReturn()
                .getResponse()
                .getContentAsString();

        String taskId = JsonPath.read(response, "$.taskId");

        assertThat(settingsVersion(delegationId)).isEqualTo(2L);

        mockMvc.perform(put(PATH + "/" + taskId)
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(taskBody(entryId, false, "대리 허용 해제")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowDelegate").value(false));

        assertThat(settingsVersion(delegationId)).isEqualTo(3L);

        mockMvc.perform(delete(PATH + "/" + taskId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isNoContent());

        assertThat(settingsVersion(delegationId)).isEqualTo(4L);
    }

    private ResultActions createTask(
            Jwt token, String entryId, boolean allowDelegate) throws Exception {

        return mockMvc.perform(post(PATH)
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(taskBody(entryId, allowDelegate, "고양이 돌봄")));
    }

    private String taskBody(
            String entryId, boolean allowDelegate, String title) {

        LocalDate shareEndDate =
                LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30);

        return """
        {
          "category": "PET",
          "title": "%s",
          "assigneeName": "담당자",
          "assigneePhone": "01000000003",
          "sharedEntryIds": ["%s"],
          "allowDelegate": %s,
          "shareEndDate": "%s"
        }
        """.formatted(title, entryId, allowDelegate, shareEndDate);
    }

    private String createLifeEntry(Jwt token) throws Exception {

        String response = mockMvc.perform(post("/api/v1/me/life-entries")
                        .header("Authorization", bearer(token))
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

        return JsonPath.read(response, "$.entryId");
    }

    private Long settingsVersion(String delegationId) {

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
        cleanUser(owner);
        cleanUser(outsider);
        cleanUser(delegate);
    }

    private void cleanUser(User user) {

        if (user == null) {
            return;
        }

        Long userId = user.getId();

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
                "DELETE FROM delegations WHERE owner_id = ? OR delegate_id = ?",
                userId, userId);

        jdbcTemplate.update(
                "DELETE FROM life_entries WHERE owner_id = ?", userId);

        userRepository.deleteById(userId);
    }
}
