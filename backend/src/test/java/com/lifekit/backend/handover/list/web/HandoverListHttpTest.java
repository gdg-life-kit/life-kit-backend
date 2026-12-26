package com.lifekit.backend.handover.list.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.handover.list.service.HandoverListService;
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
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

@org.springframework.test.annotation.DirtiesContext
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///handover_list_http",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Transactional
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/handover-list/participants.sql")
class HandoverListHttpTest {

    private static final String ROOT = "/api/v1/handovers";
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired WebApplicationContext context;
    private MockMvc mvc;

    @BeforeEach
    void prepare() {
        // #14 보안 필터 이후의 MVC 계약만 검증한다. 실제 JWT 검증은 통합 단계에서 확인한다.
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        jdbc.update("INSERT INTO delegations (id, owner_id, delegate_id, status, public_id, delegate_name, created_at, updated_at) VALUES (10, 2, 1, 'ACTIVE', 'dl_10', '대리인', NOW(), NOW())");
        jdbc.update("""
                INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, status, started_at, handover_type, situation) VALUES
                (1, 'ho_old', 1, 1, NULL, 'ENDED', '2027-01-01 15:00:00', 'SELF', 'EMERGENCY'),
                (2, 'ho_active', 2, 1, 10, 'ACTIVE', '2027-01-04 15:00:00', 'DELEGATE', 'EMERGENCY'),
                (3, 'ho_other', 3, 3, NULL, 'ACTIVE', '2027-01-05 15:00:00', 'SELF', 'EMERGENCY')
                """);
    }

    @Test
    void listsOnlyVisibleSummariesInOrder() throws Exception {
        mvc.perform(get(ROOT).principal(member("user_a")).param("ownerId", "3").param("role", "OWNER"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"items":[
                          {"handoverId":"ho_active","ownerName":"소유자B","status":"ACTIVE",
                           "startedAt":"2027-01-05T00:00:00+09:00","myRole":"DELEGATE"},
                          {"handoverId":"ho_old","ownerName":"소유자A","status":"ENDED",
                           "startedAt":"2027-01-02T00:00:00+09:00","myRole":"OWNER"}
                        ]}
                        """, org.springframework.test.json.JsonCompareMode.STRICT));
    }

    @Test
    void cannotChooseAnotherMember() throws Exception {
        mvc.perform(get(ROOT).principal(member("user_e")).param("memberId", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE handovers SET status='ENDED' WHERE id=2",
            "UPDATE delegations SET status='REVOKED' WHERE id=10"})
    void removesDelegateAccessButKeepsOwnerHistory(String change) throws Exception {
        var delegate = member("user_a");
        mvc.perform(get(ROOT).principal(delegate)).andExpect(jsonPath("$.items.length()").value(2));
        jdbc.update(change);
        mvc.perform(get(ROOT).principal(delegate)).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].handoverId").value("ho_old"));
        mvc.perform(get(ROOT).principal(member("user_b")))
                .andExpect(jsonPath("$.items[0].handoverId").value("ho_active"))
                .andExpect(jsonPath("$.items[0].myRole").value("OWNER"));
    }

    @Test
    void rejectsNonMemberAuthentication() throws Exception {
        error(get(ROOT), 401, "AUTH_REQUIRED");
        error(get(ROOT).principal(authenticated("task-link")), 401, "AUTH_REQUIRED");
        error(get(ROOT).principal(authenticated(jwt("user_a", "task-link"))), 401, "AUTH_REQUIRED");
        error(get(ROOT).principal(UsernamePasswordAuthenticationToken.unauthenticated(
                jwt("user_a", "life-kit-member"), null)), 401, "AUTH_REQUIRED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown", "USER_A", "user_e"})
    void requiresExactActiveAccount(String subject) throws Exception {
        jdbc.update("UPDATE users SET status='WITHDRAWN' WHERE id=5");
        error(get(ROOT).principal(member(subject)), 401, "AUTH_REQUIRED");
    }

    @Test
    void hidesInternalFailuresAndMapsAccessDenial() throws Exception {
        var failing = mock(HandoverListService.class);
        when(failing.list(1)).thenThrow(new AccessDeniedException("private-marker"))
                .thenThrow(new IllegalStateException("private-marker"));
        mvc = MockMvcBuilders.standaloneSetup(new HandoverListController(failing, users))
                .setControllerAdvice(new HandoverListExceptionHandler()).build();
        error(get(ROOT).principal(member("user_a")), 403, "FORBIDDEN");
        error(get(ROOT).principal(member("user_a")), 500, "INTERNAL_ERROR");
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
