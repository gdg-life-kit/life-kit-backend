package com.lifekit.backend.life.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.auth.service.JwtTokenService;
import com.lifekit.backend.auth.service.VerificationSmsSender;
import com.lifekit.backend.delegation.DelegationVerificationSupport;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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

    @MockitoBean
    private VerificationSmsSender sms;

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
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_VERIFICATION"));

        DelegationVerificationSupport.confirm(mockMvc, sms, bearer(delegateToken),
                delegate.getPhoneNumber(), delegationId);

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

    private String handoverId;

    private void createActiveHandover() {
        handoverId = "ho_" + java.util.UUID.randomUUID();
        assertThat(jdbcTemplate.update("""
                INSERT INTO handovers
                    (public_id, owner_id, initiated_by, delegation_id, handover_type,
                     situation, status, started_at)
                SELECT ?, owner_id, ?, id, 'EMERGENCY', 'OTHER', 'ACTIVE', UTC_TIMESTAMP(6)
                FROM delegations WHERE public_id = ? AND owner_id = ?
                """, handoverId, delegate.getId(), delegationId, owner.getId())).isOne();

        assertThat(jdbcTemplate.update("""
                INSERT INTO handover_recipients
                    (handover_id, contact_id, recipient_name, recipient_phone_number)
                SELECT h.id, c.id, c.name, c.phone_number
                FROM handovers h
                JOIN task_templates t ON t.user_id = h.owner_id
                JOIN contacts c ON c.id = t.contact_id AND c.user_id = h.owner_id
                WHERE h.public_id = ? AND t.public_id = ?
                """, handoverId, taskId)).isOne();

        String requestId = "rq_" + java.util.UUID.randomUUID();
        assertThat(jdbcTemplate.update("""
                INSERT INTO handover_tasks
                    (public_id, handover_recipient_id, task_template_id, title,
                     status, accepted_at, share_until)
                SELECT ?, r.id, t.id, t.title, 'ACCEPTED', UTC_TIMESTAMP(6),
                       DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 1 DAY)
                FROM handovers h
                JOIN handover_recipients r ON r.handover_id = h.id
                JOIN task_templates t ON t.contact_id = r.contact_id AND t.user_id = h.owner_id
                WHERE h.public_id = ? AND t.public_id = ?
                """, requestId, handoverId, taskId)).isOne();

        // Only the original entry ID is queried. Snapshot decryption is outside this test.
        assertThat(jdbcTemplate.update("""
                INSERT INTO handover_task_fields
                    (handover_task_id, life_entry_id, snapshot_uid, label_ciphertext, value_ciphertext)
                SELECT ht.id, e.id, UUID(), 'unused-label', 'unused-value'
                FROM handover_tasks ht
                JOIN task_share_settings s ON s.task_template_id = ht.task_template_id
                JOIN task_share_fields f ON f.share_setting_id = s.id
                JOIN life_entries e ON e.id = f.life_entry_id
                WHERE ht.public_id = ? AND e.public_id = ? AND e.owner_id = ?
                """, requestId, entryId, owner.getId())).isOne();
    }

    private org.springframework.test.web.servlet.ResultActions changeEntry(String id)
            throws Exception {
        return mockMvc.perform(put(LIFE_PATH + "/" + id)
                .header("Authorization", bearer(ownerToken))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"category":"PET","label":"new label","value":"new value"}
                        """));
    }

    private Object readEntries() throws Exception {
        String json = mockMvc.perform(get(LIFE_PATH)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].entryId").value(entryId))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return JsonPath.read(json, "$.items");
    }

    @Test
    void activeEntryUsesDifferentConflictCodesForUpdateAndDelete() throws Exception {
        createActiveHandover();
        Long before = getSettingsVersion();
        Object entries = readEntries();
        changeEntry(entryId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ENTRY_IN_USE"));
        assertThat(readEntries()).isEqualTo(entries);
        assertThat(getSettingsVersion()).isEqualTo(before);

        assertDeleteRejected(entries, before);
    }

    @Test
    void activeHandoverStillProtectsEntryAfterTaskReferenceIsRemoved() throws Exception {
        createActiveHandover();
        assertThat(jdbcTemplate.update("""
                DELETE f FROM task_share_fields f
                JOIN life_entries e ON e.id = f.life_entry_id
                WHERE e.public_id = ? AND e.owner_id = ?
                """, entryId, owner.getId())).isOne();

        assertDeleteRejected(readEntries(), getSettingsVersion());
    }

    private void assertDeleteRejected(Object entries, Long before) throws Exception {
        mockMvc.perform(delete(LIFE_PATH + "/" + entryId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ENTRY_REFERENCED"));
        assertThat(readEntries()).isEqualTo(entries);
        assertThat(getSettingsVersion()).isEqualTo(before);
    }

    @Test
    void sameOwnerCanUpdateUnsharedEntryDuringHandover() throws Exception {
        createActiveHandover();
        String json = mockMvc.perform(post(LIFE_PATH)
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"category":"PET","label":"other","value":"old"}
                                """))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String otherId = JsonPath.read(json, "$.entryId");
        assertThat(otherId).isNotBlank().isNotEqualTo(entryId);
        Long before = getSettingsVersion();
        changeEntry(otherId).andExpect(status().isOk())
                .andExpect(jsonPath("$.value").value("new value"));
        assertThat(getSettingsVersion()).isEqualTo(before);
    }

    @Test
    void endedHandoverAllowsUpdateOfPreviouslySharedEntry() throws Exception {
        createActiveHandover();
        Long before = getSettingsVersion();
        changeEntry(entryId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ENTRY_IN_USE"));
        assertThat(jdbcTemplate.update("""
                UPDATE handovers SET status = 'ENDED', ended_at = UTC_TIMESTAMP(6), ended_by = ?
                WHERE public_id = ? AND status = 'ACTIVE'
                """, owner.getId(), handoverId)).isOne();
        changeEntry(entryId).andExpect(status().isOk())
                .andExpect(jsonPath("$.value").value("new value"));
        assertThat(getSettingsVersion()).isEqualTo(before + 1);
    }

    private void removeHandover() {
        if (handoverId == null) return;
        for (String child : java.util.List.of("task_progress_logs", "handover_task_fields")) {
            jdbcTemplate.update("""
                    DELETE x FROM %s x
                    JOIN handover_tasks t ON t.id = x.handover_task_id
                    JOIN handover_recipients r ON r.id = t.handover_recipient_id
                    JOIN handovers h ON h.id = r.handover_id
                    WHERE h.public_id = ?
                    """.formatted(child), handoverId);
        }
        jdbcTemplate.update("""
                DELETE t FROM handover_tasks t
                JOIN handover_recipients r ON r.id = t.handover_recipient_id
                JOIN handovers h ON h.id = r.handover_id WHERE h.public_id = ?
                """, handoverId);
        jdbcTemplate.update("""
                DELETE r FROM handover_recipients r
                JOIN handovers h ON h.id = r.handover_id WHERE h.public_id = ?
                """, handoverId);
        jdbcTemplate.update("DELETE FROM handovers WHERE public_id = ?", handoverId);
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
        if (delegate != null) {
            jdbcTemplate.update("DELETE FROM phone_verifications WHERE bound_user_id = ? AND purpose = 'DELEGATION_CONFIRM'",
                    delegate.getId());
            jdbcTemplate.update("DELETE FROM notifications WHERE user_id = ?", delegate.getId());
        }
        if (owner != null) {
            jdbcTemplate.update("DELETE FROM notifications WHERE user_id = ?", owner.getId());
        }
        removeHandover();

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
