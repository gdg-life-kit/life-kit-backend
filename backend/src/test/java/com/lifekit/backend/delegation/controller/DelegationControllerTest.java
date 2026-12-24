package com.lifekit.backend.delegation.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.auth.service.JwtTokenService;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDateTime;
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
class DelegationControllerTest {

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.lifekit.backend.auth.service.VerificationSmsSender sender;


    private static final String PATH = "/api/v1/delegations";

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

    @BeforeEach
    void setUp() {
        owner = createUser("민지", AccountType.GENERAL);
        delegate = createUser("수진", AccountType.DELEGATE_ONLY);
        outsider = createUser("지훈", AccountType.GENERAL);

        ownerToken = jwtTokenService.issue(owner.getPublicId());
        delegateToken = jwtTokenService.issue(delegate.getPublicId());
        outsiderToken = jwtTokenService.issue(outsider.getPublicId());
    }

    @Test
    void delegationLifecycle() throws Exception {

        mockMvc.perform(get(PATH))
                .andExpect(status().isUnauthorized());

        invite(ownerToken, owner.getPhoneNumber())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SELF_INVITE"));

        invite(ownerToken, delegate.getPhoneNumber())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.direction").value("SENT"));

        String delegationId = getDelegationId();

        invite(ownerToken, outsider.getPhoneNumber())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DELEGATION_EXISTS"));

        mockMvc.perform(get(PATH)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].direction").value("SENT"));

        mockMvc.perform(get(PATH)
                        .header("Authorization", bearer(delegateToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].direction").value("RECEIVED"));

        mockMvc.perform(get(PATH)
                        .header("Authorization", bearer(outsiderToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());

        decide(outsiderToken, delegationId, "ACCEPT")
                .andExpect(status().isNotFound());

        decide(ownerToken, delegationId, "ACCEPT")
                .andExpect(status().isForbidden());

        decide(delegateToken, delegationId, "ACCEPT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_VERIFICATION"));

        var challenge = java.util.Map.of("purpose", "DELEGATION_CONFIRM",
                "delegationId", delegationId, "phone", delegate.getPhoneNumber());
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var body = json.writeValueAsString(challenge);
        mockMvc.perform(post("/api/v1/auth/challenges").contentType(MediaType.APPLICATION_JSON)
                        .content(body)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/challenges").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bearer(ownerToken)).content(body))
                .andExpect(status().isForbidden());
        String result = mockMvc.perform(post("/api/v1/auth/challenges").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bearer(delegateToken)).content(body))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        var code = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(sender).sendCode(org.mockito.ArgumentMatchers.eq(delegate.getPhoneNumber()), code.capture());
        String challengeId = JsonPath.read(result, "$.challengeId");
        String verified = mockMvc.perform(post("/api/v1/auth/verifications").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("challengeId", challengeId, "code", code.getValue()))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String proof = JsonPath.read(verified, "$.proofToken");
        String request = json.writeValueAsString(java.util.Map.of("proofToken", proof));
        String verify = PATH + "/" + delegationId + "/verify";
        mockMvc.perform(post(verify).header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isForbidden());
        mockMvc.perform(post(verify).header("Authorization", bearer(delegateToken))
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        mockMvc.perform(post(verify).header("Authorization", bearer(delegateToken))
                        .contentType(MediaType.APPLICATION_JSON).content(request)).andExpect(status().isConflict());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notifications WHERE delegation_id IN "
                + "(SELECT id FROM delegations WHERE public_id = ?)", Integer.class, delegationId)).isEqualTo(2);

        decide(delegateToken, delegationId, "ACCEPT")
                .andExpect(status().isOk());

        decide(delegateToken, delegationId, "REJECT")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DELEGATION_DECIDED"));

        mockMvc.perform(delete(PATH + "/" + delegationId)
                        .header("Authorization", bearer(outsiderToken)))
                .andExpect(status().isNotFound());

        mockMvc.perform(delete(PATH + "/" + delegationId)
                        .header("Authorization", bearer(delegateToken)))
                .andExpect(status().isNoContent());

        String savedStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM delegations WHERE public_id = ?",
                String.class,
                delegationId);

        Long version = jdbcTemplate.queryForObject(
                "SELECT settings_version FROM delegations WHERE public_id = ?",
                Long.class,
                delegationId);

        assertThat(savedStatus).isEqualTo("REVOKED");
        assertThat(version).isEqualTo(2L);
    }

    @Test
    void rejectedDelegationAllowsNewInvitation() throws Exception {

        invite(ownerToken, delegate.getPhoneNumber())
                .andExpect(status().isCreated());

        String delegationId = getDelegationId();

        decide(delegateToken, delegationId, "REJECT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));

        invite(ownerToken, outsider.getPhoneNumber())
                .andExpect(status().isCreated());
    }

    @Test
    void delegateOnlyMemberCannotInvite() throws Exception {

        invite(delegateToken, outsider.getPhoneNumber())
                .andExpect(status().isForbidden());
    }

    @Test
    void missingNameReturnsBadRequest() throws Exception {

        mockMvc.perform(post(PATH)
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
              {"phone": "%s"}
              """.formatted(delegate.getPhoneNumber())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    void relationshipCanBeOmitted() throws Exception {

        mockMvc.perform(post(PATH)
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
              {
                "name": "지정한 대리인",
                "phone": "%s"
              }
              """.formatted(delegate.getPhoneNumber())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.delegateName").value("지정한 대리인"))
                .andExpect(jsonPath("$.requestedAt").exists())
                .andExpect(jsonPath("$.relationship").doesNotExist())
                .andExpect(jsonPath("$.respondedAt").doesNotExist());
    }

    @Test
    void detailCanOnlyBeReadByParticipants() throws Exception {

        invite(ownerToken, delegate.getPhoneNumber())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.delegateName").value("지정한 대리인"))
                .andExpect(jsonPath("$.relationship").value("FAMILY"));

        String delegationId = getDelegationId();
        String detailPath = PATH + "/" + delegationId;

        mockMvc.perform(get(detailPath)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.direction").value("SENT"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.requestedAt").exists());

        mockMvc.perform(get(detailPath)
                        .header("Authorization", bearer(delegateToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.direction").value("RECEIVED"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.respondedAt").doesNotExist());

        mockMvc.perform(get(detailPath)
                        .header("Authorization", bearer(outsiderToken)))
                .andExpect(status().isNotFound());

        mockMvc.perform(get(detailPath))
                .andExpect(status().isUnauthorized());

        String savedStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM delegations WHERE public_id = ?",
                String.class,
                delegationId);

        assertThat(savedStatus).isEqualTo("PENDING");
    }

    @Test
    void firstRespondedAtIsPreservedAfterRetryAndRevoke() throws Exception {

        invite(ownerToken, delegate.getPhoneNumber())
                .andExpect(status().isCreated());

        String delegationId = getDelegationId();

        String firstResponse = decide(delegateToken, delegationId, "ACCEPT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.respondedAt").exists())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String respondedAt = JsonPath.read(firstResponse, "$.respondedAt");

        decide(delegateToken, delegationId, "ACCEPT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.respondedAt").value(respondedAt));

        mockMvc.perform(delete(PATH + "/" + delegationId)
                        .header("Authorization", bearer(ownerToken)))
                .andExpect(status().isNoContent());

        mockMvc.perform(get(PATH + "/" + delegationId)
                        .header("Authorization", bearer(delegateToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"))
                .andExpect(jsonPath("$.respondedAt").value(respondedAt));
    }

    private ResultActions invite(Jwt token, String phone) throws Exception {
        return mockMvc.perform(post(PATH)
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
          {
            "name": "지정한 대리인",
            "phone": "%s",
            "relationship": "FAMILY"
          }
          """.formatted(phone)));
    }

    private ResultActions decide(
            Jwt token, String delegationId, String decision) throws Exception {

        return mockMvc.perform(post(PATH + "/" + delegationId + "/decision")
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
            {"decision": "%s"}
            """.formatted(decision)));
    }

    private String getDelegationId() {
        return jdbcTemplate.queryForObject(
                "SELECT public_id FROM delegations WHERE owner_id = ?",
                String.class,
                owner.getId());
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
            jdbcTemplate.update("DELETE FROM phone_verifications WHERE phone_number = ?", delegate.getPhoneNumber());
        }
        if (owner != null) {
            jdbcTemplate.update("DELETE FROM notifications WHERE delegation_id IN (SELECT id FROM delegations WHERE owner_id = ?)", owner.getId());
        }
        if (owner != null) {
            jdbcTemplate.update(
                    "DELETE FROM delegations WHERE owner_id = ?",
                    owner.getId());

            userRepository.deleteById(owner.getId());
        }

        if (delegate != null) {
            userRepository.deleteById(delegate.getId());
        }

        if (outsider != null) {
            userRepository.deleteById(outsider.getId());
        }
    }
}
