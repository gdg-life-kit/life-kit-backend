package com.lifekit.backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class SessionBoundaryIntegrationTest extends SessionBoundaryFixture {
    private static final String NOTIFICATIONS = API + "/me/notifications";
    private static final String SETTINGS = NOTIFICATIONS + "/settings";
    private static final String HISTORY = API + "/me/access-logs";

    @Test
    void logoutRevokesOnlyTheCurrentSession() throws Exception {
        String other = login();
        assertMember(member);
        mvc.perform(delete(API + "/auth/session").header(AUTHORIZATION, member))
                .andExpect(status().isNoContent());
        denyMemberRoutes(member);
        mvc.perform(get(API + "/me").header(AUTHORIZATION, member)).andExpect(status().isUnauthorized());
        assertMember(other);
        assertPreview(link, id);
        mvc.perform(decision().header(AUTHORIZATION, link)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }

    @Test
    void withdrawnMemberLosesAccessWithAnAlreadyIssuedJwt() throws Exception {
        assertMember(member);
        db.update("UPDATE users SET status='WITHDRAWN' WHERE id=?", id);
        denyMemberRoutes(member);
    }

    @Test
    void credentialsAreNotInterchangeable() throws Exception {
        assertMember(member);
        assertPreview(link, id);
        denyMemberRoutes(link);
        denyLinkRoutes(401, "INVALID_LINK", member);
        assertUnchanged();
    }

    @Test
    void mixedAuthorizationHeadersAreRejectedInEitherOrder() throws Exception {
        for (String[] pair : List.of(new String[]{member, link}, new String[]{link, member})) {
            denyMemberRoutes((Object[]) pair);
            denyLinkRoutes(401, "INVALID_LINK", (Object[]) pair);
        }
        assertUnchanged();
    }

    @Test
    void taskRevocationLeavesTheOtherTaskAndMemberSessionActive() throws Exception {
        long sibling = 1000 + id;
        db.update("""
                INSERT INTO task_templates(id, public_id, user_id, contact_id, category, title)
                VALUES (?, ?, ?, ?, 'HOME', '다른 업무')
                """, sibling, "tk_" + sibling, id, id);
        String other = issue(sibling);
        assertPreview(link, id);
        assertThat(tokens.revokeForTasks(Set.of(id))).isOne();
        denyLinkRoutes(410, "ACCESS_ENDED", link);
        assertUnchanged();
        assertPreview(other, sibling);
        assertMember(member);
    }

    private void assertMember(String jwt) throws Exception {
        mvc.perform(get(LIST).header(AUTHORIZATION, jwt)).andExpect(status().isOk());
        mvc.perform(get(NOTIFICATIONS).header(AUTHORIZATION, jwt)).andExpect(status().isOk());
    }

    private MockHttpServletRequestBuilder changeSettings() {
        return put(SETTINGS).contentType("application/json").content("""
                {"handoverEnabled":false,"expiryEnabled":true}
                """);
    }

    @Test
    void onlyActiveMemberSessionCanChangeSettingsAndReadHistory() throws Exception {
        String other = login();
        mvc.perform(delete(API + "/auth/session").header(AUTHORIZATION, member))
                .andExpect(status().isNoContent());
        for (String rejected : List.of(member, link)) {
            mvc.perform(changeSettings().header(AUTHORIZATION, rejected))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get(HISTORY).header(AUTHORIZATION, rejected))
                    .andExpect(status().isUnauthorized());
        }
        // 거절된 요청은 설정을 변경할 수 없고 다른 정상 세션은 그대로 사용할 수 있다.
        mvc.perform(get(SETTINGS).header(AUTHORIZATION, other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.handoverEnabled").value(true));
        mvc.perform(changeSettings().header(AUTHORIZATION, other))
                .andExpect(status().isOk());
        mvc.perform(get(SETTINGS).header(AUTHORIZATION, other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.handoverEnabled").value(false));
        mvc.perform(get(HISTORY).header(AUTHORIZATION, other))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    private void assertPreview(String bearer, long task) throws Exception {
        mvc.perform(get(LINK).header(AUTHORIZATION, bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.requestId").value("rq_" + task));
    }

    private void denyMemberRoutes(Object... headers) throws Exception {
        for (var request : List.of(get(API + "/delegations/dl_A/tasks"), post(API + "/delegations/dl_A/handovers"),
                get(LIST), get(LIST + "/ho_" + id), post(LIST + "/ho_" + id + "/end"),
                get(NOTIFICATIONS), put(NOTIFICATIONS + "/nt_A/read"),
                get(SETTINGS), changeSettings(), get(HISTORY))) {
            mvc.perform(request.header(AUTHORIZATION, headers))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"))
                    .andExpect(header().string("Cache-Control", "no-store"));
        }
    }

    private void denyLinkRoutes(int statusCode, String code, Object... headers) throws Exception {
        for (var request : List.of(get(LINK), decision(), get(LINK + "/work"),
                post(LINK + "/records").header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType("application/json").content("{\"type\":\"COMPLETE\"}"))) {
            mvc.perform(request.header(AUTHORIZATION, headers)).andExpect(status().is(statusCode))
                    .andExpect(jsonPath("$.code").value(code))
                    .andExpect(header().string("Cache-Control", "no-store"));
        }
    }

    private void assertUnchanged() {
        assertThat(db.queryForObject("SELECT status FROM handover_tasks WHERE id=?", String.class, id))
                .isEqualTo("PENDING");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM task_progress_logs WHERE handover_task_id=?",
                Integer.class, id)).isZero();
    }
}
