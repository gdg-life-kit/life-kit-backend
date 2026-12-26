package com.lifekit.backend.task.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.auth.service.JwtTokenService;
import com.lifekit.backend.auth.service.VerificationSmsSender;
import com.lifekit.backend.task.dto.TaskRequest;
import com.lifekit.backend.task.entity.TaskCategory;
import com.lifekit.backend.task.service.TaskService;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.hibernate.resource.jdbc.spi.StatementInspector;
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
        "spring.jpa.properties.hibernate.session_factory.statement_inspector="
                + "com.lifekit.backend.task.controller.TaskControllerTest$DelegationLockInspector",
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

    @Autowired
    private TaskService taskService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private VerificationSmsSender sms;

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

        String delegationId = activateDelegation();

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

    @Test
    void taskRoutesAndDelegationVerificationRequireJwt() throws Exception {
        for (var request : List.of(get(PATH), post(PATH), put(PATH + "/task"),
                delete(PATH + "/task"), post("/api/v1/delegations/invite/verify"))) {
            mockMvc.perform(request)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        }
    }

    @Test
    void pendingVerificationBlocksGrantsOnCreateAndUpdate() throws Exception {
        String id = acceptInvitation();
        Long before = settingsVersion(id);
        ownerList().andExpect(jsonPath("$.activeDelegation").doesNotExist());
        createTask(ownerToken, entryId, true)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NO_ACTIVE_DELEGATE"));
        String result = createTask(ownerToken, entryId, false)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String taskId = JsonPath.read(result, "$.taskId");
        mockMvc.perform(put(PATH + "/" + taskId)
                        .header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(taskBody(entryId, true, "Pending task")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NO_ACTIVE_DELEGATE"));
        assertThat(activePermissions(taskId)).isZero();
        permission(ownerToken, taskId, id, before, true)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NO_ACTIVE_DELEGATE"));
        assertThat(settingsVersion(id)).isEqualTo(before);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM task_templates WHERE user_id = ?",
                Integer.class, owner.getId())).isOne();
    }

    @Test
    void existingTasksRequireExplicitSelectionEvenWithMatchingTitles() throws Exception {
        var first = taskService.create(owner.getPublicId(), permissionRequest(false));
        var second = taskService.create(owner.getPublicId(), permissionRequest(false));
        String taskId = second.taskId();
        ownerList().andExpect(jsonPath("$.activeDelegation").doesNotExist());
        permission(ownerToken, taskId, "dl_missing", 1, true)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NO_ACTIVE_DELEGATE"));

        String link = activateDelegation();
        ownerList().andExpect(jsonPath("$.activeDelegation.delegationId").value(link))
                .andExpect(jsonPath("$.activeDelegation.delegateName").value("수진"))
                .andExpect(jsonPath("$.activeDelegation.settingsVersion").value(1))
                .andExpect(jsonPath("$.activeDelegation.unallowedTaskCount").value(2));
        assertThat(activePermissions(taskId)).isZero();
        permission(ownerToken, taskId, link, 1, true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.taskId").value(taskId))
                .andExpect(jsonPath("$.delegationId").value(link))
                .andExpect(jsonPath("$.settingsVersion").value(2))
                .andExpect(jsonPath("$.allowDelegate").value(true))
                .andExpect(jsonPath("$.assigneePhone").doesNotExist());
        assertThat(activePermissions(taskId)).isOne();
        ownerList().andExpect(jsonPath("$.activeDelegation.unallowedTaskCount").value(1));
        assertThat(activePermissions(first.taskId())).isZero();
        assertThat(taskService.getTasks(owner.getPublicId()).items().getFirst())
                .usingRecursiveComparison().ignoringFields("allowDelegate").isEqualTo(second);

        permission(ownerToken, taskId, link, 2, true)
                .andExpect(status().isOk()).andExpect(jsonPath("$.settingsVersion").value(2));
        assertThat(activePermissions(taskId)).isOne();
        permission(ownerToken, taskId, link, 1, false)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SETTINGS_CHANGED"));
        permission(ownerToken, taskId, link, 2, false)
                .andExpect(status().isOk()).andExpect(jsonPath("$.settingsVersion").value(3));
        assertThat(activePermissions(taskId)).isZero();
    }

    @Test
    void permissionRequiresOwnerValidBodyAndLiveTask() throws Exception {
        String task = taskService.create(owner.getPublicId(), permissionRequest(false)).taskId();
        String link = activateDelegation();
        String path = PATH + "/" + task + "/delegate-permission";
        mockMvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(put(path).header("Authorization", bearer(ownerToken))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        mockMvc.perform(put(path).header("Authorization", bearer(ownerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"delegationId":"%s","settingsVersion":1,"allowDelegate":1}
                                """.formatted(link)))
                .andExpect(status().isBadRequest());
        permission(delegateToken, task, link, 1, true).andExpect(status().isForbidden());
        permission(outsiderToken, task, link, 1, true).andExpect(status().isNotFound());
        assertThat(activePermissions(task)).isZero();
        taskService.delete(owner.getPublicId(), task);
        permission(ownerToken, task, link, 2, true).andExpect(status().isNotFound());
    }

    @Test
    void oldScreenCannotGrantToReplacementEvenWhenVersionsMatch() throws Exception {
        String task = taskService.create(owner.getPublicId(), permissionRequest(false)).taskId();
        String old = activateDelegation();
        permission(ownerToken, task, old, 1, true).andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/delegations/" + old).header("Authorization", bearer(ownerToken)))
                .andExpect(status().isNoContent());
        ownerList().andExpect(jsonPath("$.activeDelegation").doesNotExist())
                .andExpect(jsonPath("$.items[0].allowDelegate").value(false));
        // 새 연결의 휴대폰 인증만 별도로 수행한다.
        jdbcTemplate.update("DELETE FROM phone_verifications WHERE bound_user_id=?", delegate.getId());
        org.mockito.Mockito.clearInvocations(sms);
        String replacement = activateDelegation();
        assertThat(replacement).isNotEqualTo(old);
        permission(ownerToken, task, old, 1, true)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SETTINGS_CHANGED"));
        assertThat(taskService.getTasks(owner.getPublicId()).items().getFirst().allowDelegate()).isFalse();
        permission(ownerToken, task, replacement, 1, true).andExpect(status().isOk());
        assertThat(taskService.getTasks(owner.getPublicId()).items().getFirst().allowDelegate()).isTrue();
    }

    @Test
    void missingOrExpiredDateBlocksGrantButNeverPreventsRevocation() throws Exception {
        String task = taskService.create(owner.getPublicId(), permissionRequest(false)).taskId();
        String link = activateDelegation();
        String clear = """
                UPDATE task_share_settings s JOIN task_templates t ON s.task_template_id=t.id
                SET s.share_until=? WHERE t.public_id=?
                """;
        jdbcTemplate.update(clear, null, task);
        permission(ownerToken, task, link, 1, true)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SHARE_DATE_PASSED"));
        jdbcTemplate.update(clear, LocalDateTime.now(ZoneOffset.UTC).minusDays(1), task);
        permission(ownerToken, task, link, 1, true).andExpect(status().isConflict());
        assertThat(settingsVersion(link)).isEqualTo(1L);
        jdbcTemplate.update(clear, LocalDateTime.now(ZoneOffset.UTC).plusDays(1), task);
        permission(ownerToken, task, link, 1, true).andExpect(status().isOk());
        jdbcTemplate.update(clear, null, task);
        permission(ownerToken, task, link, 2, false).andExpect(status().isOk());
        assertThat(activePermissions(task)).isZero();
    }

    @Test
    void concurrentChangesWithSameVersionCommitOnlyOnce() throws Exception {
        String task = taskService.create(owner.getPublicId(), permissionRequest(false)).taskId();
        String link = activateDelegation();
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Integer> grant = () -> {
                start.await();
                return permission(ownerToken, task, link, 1, true).andReturn().getResponse().getStatus();
            };
            var first = executor.submit(grant);
            var second = executor.submit(grant);
            start.countDown();
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(settingsVersion(link)).isEqualTo(2L);
        assertThat(activePermissions(task)).isOne();
    }

    private ResultActions ownerList() throws Exception {
        return mockMvc.perform(get(PATH).header("Authorization", bearer(ownerToken)))
                .andExpect(status().isOk());
    }

    private ResultActions permission(Jwt jwt, String task, String link, long version, boolean allowed)
            throws Exception {
        return mockMvc.perform(put(PATH + "/" + task + "/delegate-permission")
                .header("Authorization", bearer(jwt))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"delegationId":"%s","settingsVersion":%d,"allowDelegate":%s}
                        """.formatted(link, version, allowed)));
    }

    private String acceptInvitation() throws Exception {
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
        return delegationId;
    }

    private String activateDelegation() throws Exception {
        String delegationId = acceptInvitation();
        String phone = delegate.getPhoneNumber();
        String sent = mockMvc.perform(post("/api/v1/auth/challenges")
                        .header("Authorization", bearer(delegateToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"%s","purpose":"DELEGATION_CONFIRM","delegationId":"%s"}
                                """.formatted(phone, delegationId)))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String challengeId = JsonPath.read(sent, "$.challengeId");
        var code = ArgumentCaptor.forClass(String.class);
        verify(sms).sendCode(eq(phone), code.capture());
        String verified = mockMvc.perform(post("/api/v1/auth/verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"challengeId":"%s","code":"%s"}
                                """.formatted(challengeId, code.getValue())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String proof = JsonPath.read(verified, "$.proofToken");
        mockMvc.perform(post("/api/v1/delegations/" + delegationId + "/verify")
                        .header("Authorization", bearer(delegateToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"proofToken":"%s"}
                                """.formatted(proof)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        return delegationId;
    }

    @Test
    void updateRevokesPermissionCommittedWhileWaitingForDelegation() throws Exception {
        checkConcurrentRevocation(false);
    }

    @Test
    void deleteRevokesPermissionCommittedWhileWaitingForDelegation() throws Exception {
        checkConcurrentRevocation(true);
    }

    private TaskRequest permissionRequest(boolean allowed) {
        return new TaskRequest(TaskCategory.PET, "고양이 돌봄", "담당자", "01000000003",
                List.of(entryId), allowed, LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(30));
    }

    private void checkConcurrentRevocation(boolean deleting) throws Exception {
        activateDelegation();
        String userId = owner.getPublicId();
        String taskId = taskService.create(userId, permissionRequest(false)).taskId();
        CountDownLatch locking = new CountDownLatch(1);
        TransactionTemplate grant = new TransactionTemplate(transactionManager);
        grant.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);

        try (var executor = Executors.newSingleThreadExecutor()) {
            // A keeps the delegation locked after inserting the permission.
            Future<?> writer = grant.execute(tx -> {
                assertThat(taskService.update(userId, taskId, permissionRequest(true))
                        .allowDelegate()).isTrue();
                assertThat(activePermissions(taskId)).isOne();

                // B starts its own service transaction, including the initial owner read.
                Future<?> pending = executor.submit(() -> {
                    DelegationLockInspector.signal.set(locking);
                    try {
                        if (deleting) {
                            taskService.delete(userId, taskId);
                        } else {
                            taskService.update(userId, taskId, permissionRequest(false));
                        }
                    } finally {
                        DelegationLockInspector.signal.remove();
                    }
                });
                try {
                    assertThat(locking.await(10, TimeUnit.SECONDS))
                            .as("B reached the delegation locking query").isTrue();
                    assertThrows(TimeoutException.class,
                            () -> pending.get(250, TimeUnit.MILLISECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                return pending;
            });
            // A has committed. Wait until B has committed too.
            Objects.requireNonNull(writer).get(15, TimeUnit.SECONDS);
        }

        TransactionTemplate verify = new TransactionTemplate(transactionManager);
        verify.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        verify.executeWithoutResult(tx -> {
            var items = taskService.getTasks(userId).items();
            if (deleting) {
                assertThat(items).isEmpty();
                assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM task_templates WHERE public_id = ? AND deleted_at IS NOT NULL",
                        Integer.class, taskId)).isOne();
            } else {
                assertThat(items).hasSize(1);
                assertThat(items.getFirst().taskId()).isEqualTo(taskId);
                assertThat(items.getFirst().allowDelegate()).isFalse();
            }
            assertThat(activePermissions(taskId)).isZero();
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM delegation_permissions p
                    JOIN task_templates t ON t.id = p.task_template_id
                    WHERE t.public_id = ? AND p.revoked_at IS NOT NULL
                    """, Integer.class, taskId)).isOne();
        });
    }

    private int activePermissions(String taskId) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM delegation_permissions p
                JOIN task_templates t ON t.id = p.task_template_id
                WHERE t.public_id = ? AND p.revoked_at IS NULL
                """, Integer.class, taskId);
    }

    // Observe only B's locking statement. Other tests and A never signal the latch.
    public static class DelegationLockInspector implements StatementInspector {
        private static final ThreadLocal<CountDownLatch> signal = new ThreadLocal<>();

        @Override
        public String inspect(String sql) {
            CountDownLatch latch = signal.get();
            if (latch != null) {
                String statement = sql.toLowerCase(Locale.ROOT);
                if (statement.contains("delegations") && statement.contains("for update")) {
                    latch.countDown();
                }
            }
            return sql;
        }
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
        if (delegate != null) {
            jdbcTemplate.update("""
                    DELETE FROM phone_verifications
                    WHERE phone_number = ? AND purpose = 'DELEGATION_CONFIRM'
                    """, delegate.getPhoneNumber());
        }
        if (owner != null) {
            jdbcTemplate.update("DELETE FROM notifications WHERE user_id = ?", owner.getId());
        }
        if (delegate != null) {
            jdbcTemplate.update("DELETE FROM notifications WHERE user_id = ?", delegate.getId());
        }
        if (outsider != null) {
            jdbcTemplate.update("DELETE FROM notifications WHERE user_id = ?", outsider.getId());
        }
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
