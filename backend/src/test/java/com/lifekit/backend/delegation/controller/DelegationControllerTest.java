package com.lifekit.backend.delegation.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.auth.dto.VerifyRequest;
import com.lifekit.backend.auth.service.PhoneVerificationService;
import com.lifekit.backend.delegation.repository.DelegationRepository;
import com.lifekit.backend.delegation.service.DelegationService;
import com.lifekit.backend.auth.service.JwtTokenService;
import com.lifekit.backend.auth.service.VerificationSmsSender;
import com.lifekit.backend.delegation.entity.DelegationStatus;
import com.lifekit.backend.delegation.event.DelegationChangedEvent;
import com.lifekit.backend.notification.event.NotificationEvent;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "LIFE_KIT_TERMS_VERSION=test-terms",
        "LIFE_KIT_PRIVACY_VERSION=test-privacy",
        "LIFE_KIT_DELEGATE_PREAUTH_MINUTES=10",
        "AUTH_OTP_SECRET=test-only-secret-for-phone-verification",
        "LIFE_KIT_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "LIFE_KIT_DATA_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
@RecordApplicationEvents
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(
        named = "TEST_DB_URL",
        matches = "jdbc:mysql://[^/]+/life_kit_test(?:\\?.*)?")
class DelegationControllerTest {

    private static final String PATH = "/api/v1/delegations";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DelegationRepository delegations;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ApplicationEvents events;

    @MockitoBean
    private VerificationSmsSender sms;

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
        preAuthenticate();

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
        assertThat(delegations.findOneByOwnerIdAndStatus(owner.getId(), DelegationStatus.ACTIVE)).isEmpty();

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
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        decide(delegateToken, delegationId, "ACCEPT")
                .andExpect(status().isOk());

        assertThat(delegations.findOneByOwnerIdAndStatus(owner.getId(), DelegationStatus.ACTIVE))
                .get().extracting(link -> link.getPublicId()).isEqualTo(delegationId);
        assertThat(delegations.findOneByOwnerIdAndStatus(delegate.getId(), DelegationStatus.ACTIVE)).isEmpty();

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

        assertThat(events.stream(NotificationEvent.DelegationAccepted.class).count()).isOne();
        assertThat(delegations.findOneByOwnerIdAndStatus(owner.getId(), DelegationStatus.ACTIVE)).isEmpty();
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

        assertThat(events.stream(NotificationEvent.DelegationAccepted.class).count()).isZero();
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

    private String startWaiting() throws Exception {
        invite(ownerToken, delegate.getPhoneNumber()).andExpect(status().isCreated());
        String id = getDelegationId();
        decide(delegateToken, id, "ACCEPT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_VERIFICATION"));
        assertThat(events.stream(NotificationEvent.DelegationAccepted.class).count()).isZero();
        return id;
    }

    private ResultActions challenge(String purpose, String phone, String id, Jwt token) throws Exception {
        var request = post("/api/v1/auth/challenges").contentType(MediaType.APPLICATION_JSON);
        if (token != null) request.header("Authorization", bearer(token));
        String binding = id == null ? "" : ",\"delegationId\":\"" + id + "\"";
        return mockMvc.perform(request.content("""
                {"purpose":"%s","phone":"%s"%s}
                """.formatted(purpose, phone, binding)));
    }

    private String issue(String purpose, String id) throws Exception {
        String phone = delegate.getPhoneNumber();
        String result = challenge(purpose, phone, id, id == null ? null : delegateToken)
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String challengeId = JsonPath.read(result, "$.challengeId");
        var code = ArgumentCaptor.forClass(String.class);
        verify(sms).sendCode(eq(phone), code.capture());
        String verified = mockMvc.perform(post("/api/v1/auth/verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"challengeId":"%s","code":"%s"}
                                """.formatted(challengeId, code.getValue())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(verified, "$.proofToken");
    }

    private void preAuthenticate() throws Exception {
        String proof = issue("DELEGATE_AUTH", null);
        mockMvc.perform(post("/api/v1/auth/delegate-sessions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Delegate","proofToken":"%s",
                                 "termsAccepted":true,"privacyAccepted":true}
                                """.formatted(proof)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.member.userId").value(delegate.getPublicId()));
    }

    private ResultActions confirm(Jwt token, String id, String proof) throws Exception {
        return mockMvc.perform(post(PATH + "/" + id + "/verify")
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"proofToken\":\"" + proof + "\"}"));
    }

    @Test
    void generalMemberNeedsBoundProofAndOnlyActivatesOnce() throws Exception {
        // Use the general member as recipient, retaining both users for cleanup.
        User previous = delegate;
        delegate = outsider;
        outsider = previous;
        delegateToken = jwtTokenService.issue(delegate.getPublicId());
        outsiderToken = jwtTokenService.issue(outsider.getPublicId());
        String id = startWaiting();
        String before = decide(delegateToken, id, "ACCEPT")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_VERIFICATION"))
                .andReturn().getResponse().getContentAsString();
        String respondedAt = JsonPath.read(before, "$.respondedAt");
        invite(ownerToken, outsider.getPhoneNumber())
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DELEGATION_EXISTS"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT active_owner_id FROM delegations WHERE public_id = ?", Long.class, id))
                .isEqualTo(owner.getId());
        challenge("DELEGATION_CONFIRM", delegate.getPhoneNumber(), id, null)
                .andExpect(status().isUnauthorized());
        challenge("DELEGATION_CONFIRM", owner.getPhoneNumber(), id, delegateToken)
                .andExpect(status().isForbidden());
        challenge("DELEGATION_CONFIRM", delegate.getPhoneNumber(), null, delegateToken)
                .andExpect(status().isBadRequest());
        String proof = issue("DELEGATION_CONFIRM", id);
        confirm(ownerToken, id, proof).andExpect(status().isForbidden());
        confirm(outsiderToken, id, proof).andExpect(status().isNotFound());
        assertThat(events.stream(NotificationEvent.DelegationAccepted.class).count()).isZero();
        confirm(delegateToken, id, proof).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.respondedAt").value(respondedAt));
        confirm(delegateToken, id, proof).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DELEGATION_NOT_VERIFYING"));
        decide(delegateToken, id, "ACCEPT").andExpect(status().isOk());
        assertThat(events.stream(NotificationEvent.DelegationAccepted.class).count()).isOne();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM phone_verifications WHERE phone_number = ?
                AND purpose = 'DELEGATION_CONFIRM' AND consumed_at IS NOT NULL
                """, Integer.class, delegate.getPhoneNumber())).isOne();
    }

    @Test
    void expiredPreAuthenticationRequiresVerification() throws Exception {
        preAuthenticate();
        jdbcTemplate.update("""
                UPDATE phone_verifications SET verified_at = UTC_TIMESTAMP(6) - INTERVAL 11 MINUTE,
                consumed_at = UTC_TIMESTAMP(6) - INTERVAL 11 MINUTE WHERE phone_number = ?
                """, delegate.getPhoneNumber());
        startWaiting();
    }

    @Test
    void differentPreAuthenticatedAccountCannotActivate() throws Exception {
        preAuthenticate();
        jdbcTemplate.update("UPDATE phone_verifications SET bound_user_id = ? WHERE phone_number = ?",
                outsider.getId(), delegate.getPhoneNumber());
        startWaiting();
    }

    @Test
    void unconsumedDelegateAuthProofIsNotPreAuthentication() throws Exception {
        String proof = issue("DELEGATE_AUTH", null);
        String id = startWaiting();
        confirm(delegateToken, id, proof).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DELEGATION_PROOF"));
        assertStillWaiting(id);
    }

    @Test
    void consumedConfirmationCannotActivatePendingRequest() throws Exception {
        String id = startWaiting();
        String proof = issue("DELEGATION_CONFIRM", id);
        jdbcTemplate.update("UPDATE phone_verifications SET consumed_at = UTC_TIMESTAMP(6) WHERE phone_number = ?",
                delegate.getPhoneNumber());
        confirm(delegateToken, id, proof).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DELEGATION_PROOF"));
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM delegations WHERE public_id = ?",
                String.class, id)).isEqualTo("PENDING_VERIFICATION");
        assertThat(events.stream(NotificationEvent.DelegationAccepted.class).count()).isZero();
    }

    @Test
    void expiredConfirmationDoesNotActivate() throws Exception {
        String id = startWaiting();
        String proof = issue("DELEGATION_CONFIRM", id);
        jdbcTemplate.update("""
                UPDATE phone_verifications SET proof_expires_at = UTC_TIMESTAMP(6) - INTERVAL 1 MINUTE
                WHERE phone_number = ?
                """, delegate.getPhoneNumber());
        confirm(delegateToken, id, proof).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DELEGATION_PROOF"));
        assertStillWaiting(id);
    }

    @Test
    void mismatchedBindingsDoNotConsumeProof() throws Exception {
        String id = startWaiting();
        String proof = issue("DELEGATION_CONFIRM", id);
        String phone = delegate.getPhoneNumber();
        jdbcTemplate.update("UPDATE phone_verifications SET bound_user_id = ? WHERE phone_number = ?",
                outsider.getId(), phone);
        confirm(delegateToken, id, proof).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DELEGATION_PROOF"));
        jdbcTemplate.update("UPDATE phone_verifications SET bound_user_id = ?, phone_number = ? WHERE phone_number = ?",
                delegate.getId(), outsider.getPhoneNumber(), phone);
        confirm(delegateToken, id, proof).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DELEGATION_PROOF"));
        jdbcTemplate.update("UPDATE phone_verifications SET phone_number = ?, bound_delegation_id = 0 WHERE phone_number = ?",
                phone, outsider.getPhoneNumber());
        confirm(delegateToken, id, proof).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DELEGATION_PROOF"));
        assertStillWaiting(id);
    }

    private void assertStillWaiting(String id) {
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM delegations WHERE public_id = ?",
                String.class, id)).isEqualTo("PENDING_VERIFICATION");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM phone_verifications WHERE phone_number = ? AND consumed_at IS NULL
                """, Integer.class, delegate.getPhoneNumber())).isOne();
        assertThat(events.stream(NotificationEvent.DelegationAccepted.class).count()).isZero();
    }

    @Test
    void ownerRevocationPublishesOwnerOnce() throws Exception {
        verifyRevocation(ownerToken, owner.getId());
    }

    @Test
    void delegateRevocationPublishesDelegateOnce() throws Exception {
        verifyRevocation(delegateToken, delegate.getId());
    }

    private void verifyRevocation(Jwt actorToken, Long actorId) throws Exception {
        invite(ownerToken, delegate.getPhoneNumber()).andExpect(status().isCreated());
        String id = getDelegationId();
        preAuthenticate();
        decide(delegateToken, id, "ACCEPT").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        String path = PATH + "/" + id;
        mockMvc.perform(delete(path).header("Authorization", bearer(actorToken)))
                .andExpect(status().isNoContent());
        assertRevokedOnce(id, actorId);
        mockMvc.perform(delete(path).header("Authorization", bearer(actorToken)))
                .andExpect(status().isNoContent());
        assertRevokedOnce(id, actorId);
    }

    private void assertRevokedOnce(String id, Long actorId) {
        assertThat(events.stream(DelegationChangedEvent.class)
                .filter(event -> id.equals(event.delegationPublicId()))
                .filter(event -> event.status() == DelegationStatus.REVOKED)
                .map(DelegationChangedEvent::actorId)
                .toList()).containsExactly(actorId);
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

    @Autowired private PlatformTransactionManager transactions;
    @Autowired private PhoneVerificationService phoneService;
    @Autowired private DelegationService delegationService;

    private VerifyRequest confirmationCode(String id) throws Exception {
        String phone = delegate.getPhoneNumber();
        String json = challenge("DELEGATION_CONFIRM", phone, id, delegateToken)
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        var code = ArgumentCaptor.forClass(String.class);
        verify(sms).sendCode(eq(phone), code.capture());
        return new VerifyRequest(JsonPath.read(json, "$.challengeId"), code.getValue());
    }

    private ResultActions submitCode(VerifyRequest request) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/verifications")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"challengeId":"%s","code":"%s"}
                        """.formatted(request.challengeId(), request.code())));
    }

    private ResultActions cancel(String id) throws Exception {
        return mockMvc.perform(delete(PATH + "/" + id).header("Authorization", bearer(ownerToken)));
    }

    private void assertInvalidated() {
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM phone_verifications
                WHERE phone_number = ? AND purpose = 'DELEGATION_CONFIRM'
                  AND code_hash IS NULL AND proof_token_hash IS NULL AND proof_expires_at IS NULL
                """, Integer.class, delegate.getPhoneNumber())).isOne();
    }

    private String secondInvitation() throws Exception {
        String json = invite(outsiderToken, delegate.getPhoneNumber())
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(json, "$.delegationId");
        decide(delegateToken, id, "ACCEPT").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_VERIFICATION"));
        return id;
    }

    @Test
    void cancellationRejectsOldCodeWithoutResettingSendLimits() throws Exception {
        String id = startWaiting();
        VerifyRequest request = confirmationCode(id);
        String sql = """
                SELECT send_count, send_window_started_at, expires_at FROM phone_verifications
                WHERE challenge_id = ?
                """;
        var before = jdbcTemplate.queryForMap(sql, request.challengeId());
        cancel(id).andExpect(status().isNoContent());
        submitCode(request).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_VERIFICATION_CODE"))
                .andExpect(jsonPath("$.proofToken").doesNotExist());
        assertInvalidated();
        assertThat(jdbcTemplate.queryForMap(sql, request.challengeId())).isEqualTo(before);
        challenge("DELEGATION_CONFIRM", delegate.getPhoneNumber(), secondInvitation(), delegateToken)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_REQUESTS"));
    }

    @Test
    void cancellationRemovesUnusedProofAndPreservesSignup() throws Exception {
        String id = startWaiting();
        String proof = issue("DELEGATION_CONFIRM", id);
        String phone = delegate.getPhoneNumber();
        challenge("SIGNUP", phone, null, null).andExpect(status().isAccepted());
        String sql = "SELECT * FROM phone_verifications WHERE phone_number = ? AND purpose = 'SIGNUP'";
        var before = jdbcTemplate.queryForMap(sql, phone);
        cancel(id).andExpect(status().isNoContent());
        assertInvalidated();
        assertThat(jdbcTemplate.queryForMap(sql, phone)).isEqualTo(before);
        confirm(delegateToken, id, proof).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DELEGATION_NOT_VERIFYING"));
    }

    @Test
    void cancelDoesNotInvalidateAnotherOwnersConfirmationForSameRecipient() throws Exception {
        String first = startWaiting();
        String second = secondInvitation();
        String proof = issue("DELEGATION_CONFIRM", second);
        cancel(first).andExpect(status().isNoContent());
        confirm(delegateToken, second, proof).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void cancellationPreservesAlreadyConsumedProof() throws Exception {
        String id = startWaiting();
        String proof = issue("DELEGATION_CONFIRM", id);
        confirm(delegateToken, id, proof).andExpect(status().isOk());
        String sql = """
                SELECT proof_token_hash, consumed_at FROM phone_verifications
                WHERE bound_user_id = ? AND purpose = 'DELEGATION_CONFIRM' AND consumed_at IS NOT NULL
                """;
        var before = jdbcTemplate.queryForMap(sql, delegate.getId());
        cancel(id).andExpect(status().isNoContent());
        assertThat(jdbcTemplate.queryForMap(sql, delegate.getId())).isEqualTo(before);
    }

    @Test
    void cancellationWaitsForVerificationThenInvalidatesProof() throws Exception {
        raceCancellation(false);
    }

    @Test
    void verificationWaitsForCancellationThenRejectsCode() throws Exception {
        raceCancellation(true);
    }

    private void raceCancellation(boolean cancelFirst) throws Exception {
        String id = startWaiting();
        VerifyRequest request = confirmationCode(id);
        var transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        try (var worker = Executors.newSingleThreadExecutor()) {
            Future<ResultActions> waiting = transaction.execute(tx -> {
                if (cancelFirst) {
                    delegationService.revoke(owner.getPublicId(), id);
                } else {
                    assertThat(phoneService.verifyCode(request).proofToken()).isNotBlank();
                }
                Future<ResultActions> other = worker.submit(
                        () -> cancelFirst ? submitCode(request) : cancel(id));
                awaitVerificationLock(other);
                return other;
            });
            var response = Objects.requireNonNull(waiting).get(10, TimeUnit.SECONDS);
            if (cancelFirst) {
                response.andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.code").value("INVALID_VERIFICATION_CODE"));
            } else {
                response.andExpect(status().isNoContent());
            }
        }
        assertInvalidated();
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM delegations WHERE public_id = ?",
                String.class, id)).isEqualTo("REVOKED");
    }

    private void awaitVerificationLock(Future<?> other) {
        long start = System.nanoTime();
        while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(20)) {
            assertThat(other.isDone()).as("Second request must wait for the row").isFalse();
            if (Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l
                          ON l.ENGINE = w.ENGINE AND l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                        WHERE w.BLOCKING_THREAD_ID = PS_CURRENT_THREAD_ID()
                          AND l.OBJECT_SCHEMA = DATABASE()
                          AND l.OBJECT_NAME = 'phone_verifications' AND l.LOCK_STATUS = 'WAITING'
                    )
                    """, Boolean.class))) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("No MySQL lock wait observed on phone_verifications");
    }

    @AfterEach
    void cleanUp() {
        if (owner != null) {
            jdbcTemplate.update("DELETE FROM notifications WHERE user_id = ?", owner.getId());
        }
        if (delegate != null) {
            jdbcTemplate.update("DELETE FROM notifications WHERE user_id = ?", delegate.getId());
        }
        if (outsider != null) {
            jdbcTemplate.update("DELETE FROM notifications WHERE user_id = ?", outsider.getId());
        }
        for (User user : new User[] {delegate, outsider}) {
            if (user != null) {
                jdbcTemplate.update("DELETE FROM phone_verifications WHERE phone_number = ?", user.getPhoneNumber());
                jdbcTemplate.update("DELETE FROM user_consents WHERE user_id = ?", user.getId());
            }
        }
        if (outsider != null) {
            jdbcTemplate.update("DELETE FROM delegations WHERE owner_id = ?", outsider.getId());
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
