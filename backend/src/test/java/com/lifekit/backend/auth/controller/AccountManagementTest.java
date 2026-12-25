package com.lifekit.backend.auth.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.auth.service.JwtTokenService;
import com.lifekit.backend.auth.service.VerificationSmsSender;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {
        // CI와 로컬 모두 외부 발송 키 없이 테스트 컨텍스트마다 독립적인 인증 키를 사용한다.
        "AUTH_OTP_SECRET=${random.uuid}",
        "spring.flyway.locations=classpath:db/migration,classpath:account-test-migrations",
        "spring.datasource.username=test", "spring.datasource.password=test",
        "spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///account_management",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("local")
class AccountManagementTest {
    private static final String ME = "/api/v1/me";
    private static final String AUTH = "/api/v1/auth/";
    private final String current = UUID.randomUUID().toString();
    private final String next = UUID.randomUUID().toString();
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired JwtTokenService tokens;
    @MockitoBean VerificationSmsSender sender;

    @Test
    void resetRequiresSingleUseProofAndInvalidatesAllSessions() throws Exception {
        String phone = "01000000601";
        User user = member(phone);
        String first = bearer(user);
        String second = login(phone, current);
        String proof = proof(phone, "PASSWORD_RESET", null);
        String body = resetBody(proof);
        send(post(AUTH + "password-reset"), body, 204);
        send(post(AUTH + "password-reset"), body, 400);
        rejected(first);
        rejected(second);
        login(phone, next);
        send(post(AUTH + "login"), loginBody(phone, current), 401);
    }

    @Test
    void unknownAndPasswordlessAccountsReceiveNoResetSms() throws Exception {
        for (AccountType type : new AccountType[]{AccountType.GENERAL, AccountType.DELEGATE_ONLY}) {
            String phone = type == AccountType.GENERAL ? "01000000602" : "01000000603";
            User user = users.saveAndFlush(new User("테스트", phone, null, type, LocalDateTime.now(ZoneOffset.UTC)));
            challenge(phone, "PASSWORD_RESET", null, 202);
            send(delete(ME).header(AUTHORIZATION, bearer(user)), credentials(), 403);
        }
        challenge("01000000604", "PASSWORD_RESET", null, 202);
        verifyNoInteractions(sender);
    }

    @Test
    void renameAndChangePasswordRequireReauthenticationAndRejectStaleProof() throws Exception {
        String phone = "01000000605";
        String session = bearer(member(phone));
        String body = """
                {"name":"수정 회원","currentPassword":"%s"}
                """;
        send(put(ME), body.formatted(current), 401);
        send(put(ME).header(AUTHORIZATION, session), body.formatted(next), 403);
        send(put(ME).header(AUTHORIZATION, session), body.formatted(current), 204);
        rejected(session);
        assertThat(users.findByPhoneNumber(phone).orElseThrow().getName()).isEqualTo("수정 회원");
        String renewed = login(phone, current);
        String reset = proof(phone, "PASSWORD_RESET", null);
        send(put(ME + "/password").header(AUTHORIZATION, renewed), """
                {"currentPassword":"%s","newPassword":"%s"}
                """.formatted(current, next), 204);
        rejected(renewed);
        send(post(AUTH + "password-reset"), resetBody(reset), 400);
        login(phone, next);
    }

    @Test
    void phoneProofIsBoundToMemberAndPurpose() throws Exception {
        String oldPhone = "01000000606";
        String newPhone = "01000000607";
        String first = bearer(member(oldPhone));
        String second = bearer(member("01000000608"));
        challenge(newPhone, "PHONE_CHANGE", null, 401);
        String proof = proof(newPhone, "PHONE_CHANGE", first);
        send(post(AUTH + "password-reset"), resetBody(proof), 400);
        String body = phoneBody(proof);
        send(put(ME + "/phone").header(AUTHORIZATION, second), body, 400);
        send(put(ME + "/phone").header(AUTHORIZATION, first), body, 204);
        rejected(first);
        assertThat(users.findByPhoneNumber(oldPhone)).isEmpty();
        login(newPhone, current);
    }

    @Test
    void partialSchemaCannotLeaveHalfDeletedAccount() throws Exception {
        boolean hasRelatedData = hasRelatedSchema();
        String phone = "01000000613";
        User user = member(phone);
        String session = bearer(user);
        if (hasRelatedData) {
            jdbc.execute("RENAME TABLE notification_settings TO unavailable_settings");
        } else {
            jdbc.execute("CREATE TABLE notification_settings(user_id BIGINT)");
        }
        try {
            String response = send(delete(ME).header(AUTHORIZATION, session), credentials(), 503);
            assertThat(JsonPath.<String>read(response, "$.code")).isEqualTo("WITHDRAWAL_UNAVAILABLE");
            assertThat(users.findByPhoneNumber(phone)).isPresent();
            mvc.perform(get(ME).header(AUTHORIZATION, session)).andExpect(status().isOk());
        } finally {
            if (hasRelatedData) {
                jdbc.execute("RENAME TABLE unavailable_settings TO notification_settings");
            } else {
                jdbc.execute("DROP TABLE notification_settings");
            }
        }
    }

    @Test
    void duplicatePhoneDoesNotReplaceEitherAccount() throws Exception {
        String phone = "01000000609";
        String other = "01000000610";
        String session = bearer(member(phone));
        member(other);
        String proof = proof(other, "PHONE_CHANGE", session);
        send(put(ME + "/phone").header(AUTHORIZATION, session), phoneBody(proof), 409);
        mvc.perform(get(ME).header(AUTHORIZATION, session)).andExpect(status().isOk());
    }

    @Test
    void withdrawalRespectsExistingSchemaAndPreservesHistory() throws Exception {
        String phone = "01000000611";
        User owner = member(phone);
        User delegate = member("01000000612");
        String session = bearer(owner);
        if (!hasRelatedSchema()) {
            // 기본 브랜치의 빈 DB에서 회원 단독 탈퇴와 번호 재사용도 확인한다.
            assertThat(count("information_schema.tables WHERE table_schema=DATABASE() AND table_name='handovers'")).isZero();
            send(delete(ME).header(AUTHORIZATION, session), credentials(), 204);
            rejected(session);
            assertThat(users.findByPhoneNumber(phone)).isEmpty();
            assertThat(users.findById(owner.getId()).orElseThrow().getPasswordHash()).isNull();
            member(phone);
            return;
        }
        seed(owner.getId(), delegate.getId());
        jdbc.update("INSERT INTO notification_settings(user_id) VALUES(?),(?)", owner.getId(), delegate.getId());
        jdbc.update("""
                INSERT INTO life_entries(id,public_id,owner_id,category,label_ciphertext,value_ciphertext,created_at,updated_at)
                VALUES(1,'le_test',?,'HOME',UUID(),UUID(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, owner.getId());
        jdbc.update("INSERT INTO task_share_settings(id,task_template_id) VALUES(1,1)");
        jdbc.update("INSERT INTO task_share_fields(share_setting_id,life_entry_id) VALUES(1,1)");
        jdbc.update("INSERT INTO delegation_permissions(delegation_id,task_template_id) VALUES(1,1)");
        String reset = proof(phone, "PASSWORD_RESET", null);
        jdbc.update("""
                INSERT INTO sms_messages(handover_task_id,message_type,recipient_phone_number)
                VALUES(1,'TASK_REQUEST','01000000000')
                """);
        for (String token : new String[]{session, bearer(delegate)}) {
            send(delete(ME).header(AUTHORIZATION, token), credentials(), 409);
        }
        assertThat(count("delegations WHERE status='ACTIVE'")).isOne();
        assertThat(count("life_entries")).isOne();
        jdbc.update("UPDATE handovers SET status='ENDED', ended_at=UTC_TIMESTAMP() WHERE id=1");
        send(delete(ME).header(AUTHORIZATION, session), credentials(), 204);
        rejected(session);
        assertThat(users.findByPhoneNumber(phone)).isEmpty();
        assertThat(users.findById(owner.getId()).orElseThrow().getPasswordHash()).isNull();
        assertThat(count("delegations WHERE status='REVOKED'")).isOne();
        assertThat(count("task_access_tokens WHERE revoked_at IS NOT NULL")).isOne();
        assertThat(count("sms_messages WHERE status='FAILED' AND next_retry_at IS NULL")).isOne();
        assertThat(count("handovers WHERE status='ENDED'")).isOne();
        assertThat(count("access_logs")).isEqualTo(3);
        assertThat(count("life_entries")).isZero();
        assertThat(count("task_share_settings")).isZero();
        assertThat(count("task_share_fields")).isZero();
        assertThat(count("delegation_permissions WHERE revoked_at IS NOT NULL")).isOne();
        assertThat(jdbc.queryForObject("SELECT user_id FROM notification_settings", Long.class))
                .isEqualTo(delegate.getId());
        member(phone);
        send(post(AUTH + "password-reset"), resetBody(reset), 400);
        assertThat(count("task_templates WHERE deleted_at IS NOT NULL")).isOne();
        mvc.perform(get(ME).header(AUTHORIZATION, bearer(delegate))).andExpect(status().isOk());
    }

    private boolean hasRelatedSchema() {
        boolean available = count("information_schema.tables WHERE table_schema=DATABASE() AND table_name='handovers'") == 1;
        if (Boolean.getBoolean("account.fullSchema")) {
            assertThat(available).as("V5~V17 테스트 마이그레이션 적용").isTrue();
        }
        return available;
    }

    private int count(String clause) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + clause, Integer.class);
    }

    private User member(String phone) {
        return users.saveAndFlush(new User("테스트", phone, encoder.encode(current),
                AccountType.GENERAL, LocalDateTime.now(ZoneOffset.UTC)));
    }

    private String bearer(User user) {
        return "Bearer " + tokens.issue(user).getTokenValue();
    }

    private void rejected(String session) throws Exception {
        mvc.perform(get(ME).header(AUTHORIZATION, session)).andExpect(status().isUnauthorized());
    }

    private String proof(String phone, String purpose, String session) throws Exception {
        String challenge = challenge(phone, purpose, session, 202);
        var code = ArgumentCaptor.forClass(String.class);
        verify(sender).sendCode(eq(phone), code.capture());
        String response = send(post(AUTH + "verifications"), """
                {"challengeId":"%s","code":"%s"}
                """.formatted(JsonPath.<String>read(challenge, "$.challengeId"), code.getValue()), 200);
        return JsonPath.read(response, "$.proofToken");
    }

    private String challenge(String phone, String purpose, String session, int expected) throws Exception {
        var request = post(AUTH + "challenges");
        if (session != null) request.header(AUTHORIZATION, session);
        return send(request, """
                {"phone":"%s","purpose":"%s"}
                """.formatted(phone, purpose), expected);
    }

    private String send(MockHttpServletRequestBuilder request, String body, int expected) throws Exception {
        return mvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    }

    private String login(String phone, String password) throws Exception {
        String result = send(post(AUTH + "login"), loginBody(phone, password), 200);
        return "Bearer " + JsonPath.<String>read(result, "$.accessToken");
    }

    private String loginBody(String phone, String password) {
        return """
                {"phone":"%s","password":"%s"}
                """.formatted(phone, password);
    }

    private String credentials() {
        return """
                {"currentPassword":"%s"}
                """.formatted(current);
    }

    private String resetBody(String proof) {
        return """
                {"proofToken":"%s","newPassword":"%s"}
                """.formatted(proof, next);
    }

    private String phoneBody(String proof) {
        return """
                {"proofToken":"%s","currentPassword":"%s"}
                """.formatted(proof, current);
    }

    private void seed(long owner, long delegate) {
        jdbc.update("INSERT INTO contacts(id,user_id,name,phone_number) VALUES(1,?,'변경된 이름','01000000000')", owner);
        jdbc.update("""
                INSERT INTO task_templates(id,public_id,user_id,contact_id,category,title)
                VALUES(1,'tk_history',?,1,'HOME','수정 후 제목')
                """, owner);
        jdbc.update("""
                INSERT INTO delegations(id,public_id,owner_id,delegate_id,status,delegate_name,created_at,updated_at)
                VALUES(1,'dl_history',?,?,'ACTIVE','대리인',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, owner, delegate);
        jdbc.update("""
                INSERT INTO handovers(id,public_id,owner_id,initiated_by,delegation_id,handover_type,situation,status,ended_at)
                VALUES(1,'ho_history',?,?,1,'EMERGENCY','OTHER','ACTIVE',NULL)
                """, owner, delegate);
        jdbc.update("""
                INSERT INTO handover_recipients(id,handover_id,contact_id,recipient_name,recipient_phone_number)
                VALUES(1,1,1,'지정 담당자','01000000000')
                """);
        jdbc.update("""
                INSERT INTO handover_tasks(id,public_id,handover_recipient_id,task_template_id,title,share_until,status)
                VALUES(1,'req_history',1,1,'화분 관리','2026-12-26','ACCEPTED')
                """);
        jdbc.update("""
                INSERT INTO task_access_tokens(id,handover_task_id,token_hash,created_at,expires_at,revoked_at)
                VALUES(1,1,SHA2(UUID(),256),'2026-12-20','2026-12-26',NULL)
                """);
        // 같은 시각이면 나중에 기록된 요청이 먼저 나온다. 다른 종류의 이벤트는 노출하지 않는다.
        jdbc.update("""
                INSERT INTO access_logs(handover_task_id,access_token_id,action,success,accessed_at)
                VALUES(1,1,'READ_SHARED_INFO',TRUE,'2026-12-24 16:00:00'),
                      (1,1,'READ_SHARED_INFO',FALSE,'2026-12-24 16:00:00'),
                      (1,1,'OTHER',TRUE,'2026-12-25 16:00:00')
                """);
    }
}
