package com.lifekit.backend.notification.web;

import static com.lifekit.backend.notification.entity.NotificationType.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.notification.event.NotificationEvent.DelegationAccepted;
import com.lifekit.backend.notification.service.NotificationService;
import com.lifekit.backend.user.repository.UserRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

@DirtiesContext
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///notification_http",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Transactional
@Sql(statements = {
        """
        INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
        VALUES (1, 'u_a', '테스트A', 'dummy-a', 'GENERAL', NOW(), NOW()),
               (2, 'u_b', '테스트B', 'dummy-b', 'GENERAL', NOW(), NOW());
        """,
        """
        INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
        VALUES (3, 'dl_a', 2, 1, 'delegate', 'PENDING', NOW(), NOW());
        """,
        """
        INSERT INTO handovers (id, public_id, owner_id, initiated_by, handover_type, situation)
        VALUES (4, 'ho_a', 1, 1, 'SELF', 'EMERGENCY');
        """
})
class NotificationHttpTest {

    private static final String ROOT = "/api/v1/me/notifications";
    private static final String READ = ROOT + "/{notificationId}/read";

    @Autowired NotificationService service;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    private MockMvc mvc;

    @BeforeEach
    void setup(@Autowired WebApplicationContext context) {
        // 실제 JWT와 세션 회수는 NotificationJwtTest에서 검증하고 여기서는 MVC와 DB 동작을 분리해 확인한다.
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void inboxUsesOnlyAuthenticatedSubjectAndPublicReferences() throws Exception {
        var first = invite();
        var last = service.create("reject", 1, TASK_REJECTED, "거절", "내용", null, 4L, null);
        service.create("other", 2, TASK_REJECTED, "other-title", "내용", null, 4L, null);
        var response = mvc.perform(get(ROOT).principal(member("u_a")).param("userId", "2"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].notificationId").value(last))
                .andExpect(jsonPath("$.items[0].handoverId").value("ho_a"))
                .andExpect(jsonPath("$.items[0].delegationId").doesNotExist())
                .andExpect(jsonPath("$.items[1].notificationId").value(first))
                .andExpect(jsonPath("$.items[1].delegationId").value("dl_a"))
                .andExpect(jsonPath("$.items[1].read").value(false))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).contains("+09:00")
                .doesNotContain("dummy-a", "eventKey", "userId", "other-title");
    }

    @Test
    void onlyRequesterSeesCompletionAfterVerificationAndReplayPreservesReadState(
            @Autowired WebApplicationContext context) throws Exception {
        var requester = member("u_b");
        var accepted = new DelegationAccepted(3);
        jdbc.update("UPDATE delegations SET status='PENDING_VERIFICATION' WHERE id=3");
        context.publishEvent(accepted);
        mvc.perform(get(ROOT).principal(requester)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());

        jdbc.update("UPDATE delegations SET status='ACTIVE' WHERE id=3");
        context.publishEvent(accepted);
        mvc.perform(get(ROOT).principal(requester)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].type").value("DELEGATION_ACCEPTED"))
                .andExpect(jsonPath("$.items[0].title").value("대리인 연결 완료"))
                .andExpect(jsonPath("$.items[0].delegationId").value("dl_a"))
                .andExpect(jsonPath("$.items[0].read").value(false))
                .andExpect(jsonPath("$.items[0].handoverId").doesNotExist())
                .andExpect(jsonPath("$.items[0].taskId").doesNotExist());
        mvc.perform(get(ROOT).principal(member("u_a"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());

        var id = service.inbox(2).items().getFirst().notificationId();
        mvc.perform(put(READ, id).principal(requester)).andExpect(status().isNoContent());
        context.publishEvent(accepted);
        mvc.perform(get(ROOT).principal(requester)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].notificationId").value(id))
                .andExpect(jsonPath("$.items[0].read").value(true));
    }

    @Test
    void emptyInboxReturnsAnEmptyList() throws Exception {
        mvc.perform(get(ROOT).principal(member("u_b"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void repeatedReadIsBodylessAndDoesNotAnswerInvitation() throws Exception {
        var id = invite();
        for (int i = 0; i < 2; i++) {
            mvc.perform(put(READ, id).principal(member("u_a")))
                    .andExpect(status().isNoContent()).andExpect(content().string(""))
                    .andExpect(header().string("Cache-Control", "no-store"));
        }
        assertThat(service.inbox(1).items().getFirst().read()).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM delegations WHERE id=3", String.class)).isEqualTo("PENDING");
    }

    @Test
    void foreignAndMissingNotificationsAreIndistinguishable() throws Exception {
        var id = invite();
        error(put(READ, id).principal(member("u_b")).param("userId", "1"), 404, "NOT_FOUND");
        error(put(READ, "nt_missing").principal(member("u_b")), 404, "NOT_FOUND");
        assertThat(service.inbox(1).items().getFirst().read()).isFalse();
    }

    @Test
    void validatesPublicIdLengthAndCharacters() throws Exception {
        error(put(READ, "a".repeat(64)).principal(member("u_a")), 404, "NOT_FOUND");
        error(put(READ, "a".repeat(65)).principal(member("u_a")), 400, "INVALID_INPUT");
        error(put(READ, "nt.bad").principal(member("u_a")), 400, "INVALID_INPUT");
    }

    @Test
    void rejectsMissingAuthenticationAndNonMemberPrincipals() throws Exception {
        error(get(ROOT).param("userId", "1"), 401, "AUTH_REQUIRED");
        error(put(READ, invite()).principal(authenticated("task-link")), 401, "AUTH_REQUIRED");
        error(get(ROOT).principal(authenticated(jwt("u_a", "other"))), 401, "AUTH_REQUIRED");
        error(get(ROOT).principal(UsernamePasswordAuthenticationToken.unauthenticated(
                jwt("u_a", "life-kit-member"), null)), 401, "AUTH_REQUIRED");
        assertThat(service.inbox(1).items().getFirst().read()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"u_missing", "U_A", "u_a"})
    void rejectsMissingCaseMismatchedAndWithdrawnUsers(String subject) throws Exception {
        if ("u_a".equals(subject)) {
            jdbc.update("UPDATE users SET status='WITHDRAWN' WHERE id=1");
        }
        error(get(ROOT).principal(member(subject)), 401, "AUTH_REQUIRED");
    }

    @Test
    void hidesInternalFailuresAndMapsAccessDenial() throws Exception {
        var failing = mock(NotificationService.class);
        when(failing.inbox(1)).thenThrow(new AccessDeniedException("private-marker"))
                .thenThrow(new IllegalStateException("private-marker"));
        mvc = MockMvcBuilders.standaloneSetup(new NotificationController(failing, users))
                .setControllerAdvice(new NotificationExceptionHandler()).build();
        error(get(ROOT).principal(member("u_a")), 403, "FORBIDDEN");
        error(get(ROOT).principal(member("u_a")), 500, "INTERNAL_ERROR");
    }

    private String invite() {
        return service.create("invite", 1, DELEGATION_INVITED, "지정", "내용", 3L, null, null);
    }

    private Authentication member(String subject) {
        return authenticated(jwt(subject, "life-kit-member"));
    }

    private Jwt jwt(String subject, String audience) {
        return Jwt.withTokenValue(UUID.randomUUID().toString()).header("typ", "JWT")
                .subject(subject).audience(List.of(audience)).build();
    }

    private Authentication authenticated(Object principal) {
        return UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of());
    }

    private void error(MockHttpServletRequestBuilder request, int expected, String code) throws Exception {
        var response = mvc.perform(request).andExpect(status().is(expected))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.traceId").isNotEmpty()).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("private-marker", "dummy-a");
    }
}
