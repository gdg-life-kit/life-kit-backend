package com.lifekit.backend.home.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

    @BeforeEach
    void setUp() {

        owner = createUser("민지", AccountType.GENERAL);
        delegate = createUser("수진", AccountType.DELEGATE_ONLY);

        ownerToken = jwtTokenService.issue(owner.getPublicId());
        delegateToken = jwtTokenService.issue(delegate.getPublicId());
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
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_VERIFICATION"));

        getHome().andExpect(status().isOk())
                .andExpect(jsonPath("$.delegateConnected").value(false))
                .andExpect(jsonPath("$.emergencyReady").value(false));

        DelegationVerificationSupport.confirm(mockMvc, sms, bearer(delegateToken),
                delegate.getPhoneNumber(), delegationId);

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
    void homeTracksOnlyOwnersActiveHandoverAndUnreadNotifications() throws Exception {
        User another = createUser("다른 회원", AccountType.GENERAL);
        String handover = "ho_" + owner.getPublicId();
        String other = "ho_" + another.getPublicId();
        try {
            // 동일한 DB에서 다른 회원의 인계와 알림이 섞이지 않는지 확인한다.
            jdbcTemplate.update("""
                    INSERT INTO handovers(public_id, owner_id, initiated_by, handover_type, situation, started_at)
                    VALUES (?, ?, ?, 'SELF', 'OTHER', UTC_TIMESTAMP(6)),
                           (?, ?, ?, 'SELF', 'OTHER', UTC_TIMESTAMP(6))
                    """, handover, owner.getId(), owner.getId(), other, another.getId(), another.getId());
            jdbcTemplate.update("""
                    INSERT INTO notifications(public_id, user_id, event_key, handover_id, notification_type, title, message)
                    SELECT CONCAT('nt_', public_id), owner_id, public_id, id, 'DELIVERY_FAILED', '문자', '발송 실패'
                    FROM handovers WHERE public_id IN (?, ?)
                    """, handover, other);

            getHome().andExpect(status().isOk())
                    .andExpect(jsonPath("$.activeHandoverIds.length()").value(1))
                    .andExpect(jsonPath("$.activeHandoverIds[0]").value(handover))
                    .andExpect(jsonPath("$.unreadCount").value(1));

            jdbcTemplate.update("UPDATE notifications SET is_read=TRUE WHERE public_id=?", "nt_" + handover);
            jdbcTemplate.update("""
                    UPDATE handovers SET status='ENDED', ended_at=UTC_TIMESTAMP(6), ended_by=owner_id
                    WHERE public_id=?
                    """, handover);
            getHome().andExpect(status().isOk())
                    .andExpect(jsonPath("$.activeHandoverIds").isEmpty())
                    .andExpect(jsonPath("$.unreadCount").value(0));
        } finally {
            jdbcTemplate.update("DELETE FROM notifications WHERE public_id IN (?, ?)", "nt_" + handover, "nt_" + other);
            jdbcTemplate.update("DELETE FROM handovers WHERE public_id IN (?, ?)", handover, other);
            userRepository.deleteById(another.getId());
        }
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
            jdbcTemplate.update("DELETE FROM phone_verifications WHERE bound_user_id = ? AND purpose = 'DELEGATION_CONFIRM'",
                    delegate.getId());
            jdbcTemplate.update("DELETE FROM notifications WHERE user_id = ?", delegate.getId());
        }
        if (owner != null) {
            jdbcTemplate.update("DELETE FROM notifications WHERE user_id = ?", owner.getId());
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
