package com.lifekit.backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.CACHE_CONTROL;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class LinkBoundaryTest extends SessionBoundaryFixture {

    @Test
    void credentialsAreNotInterchangeable() throws Exception {
        mvc.perform(get(LIST).header(AUTHORIZATION, member)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].handoverId").value("ho_" + id));
        denyMember(link);
        denyLinks(401, "INVALID_LINK", member);
        denyLinks(401, "INVALID_LINK", "Bearer " + "a".repeat(43));
    }

    @Test
    void duplicateHeadersAreRejectedInEitherOrder() throws Exception {
        denyMember(member, link);
        denyMember(link, member);
        denyLinks(401, "INVALID_LINK", member, link);
        denyLinks(401, "INVALID_LINK", link, member);
    }

    @Test
    void linkUsesTaskPermissionsWithoutMemberAuthentication() throws Exception {
        mvc.perform(get(LINK).header(AUTHORIZATION, link)).andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, "no-store")).andExpect(jsonPath("$.requestId").value("rq_" + id))
                .andExpect(result -> assertThat(result.getRequest().getUserPrincipal()).isNull());
        mvc.perform(get(LINK + "/work").header(AUTHORIZATION, link)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REQUEST_FORBIDDEN"));
        mvc.perform(decision().header(AUTHORIZATION, link)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
        mvc.perform(get(LINK + "/work").header(AUTHORIZATION, link)).andExpect(status().isOk());
        mvc.perform(recordRequest().header(AUTHORIZATION, link)).andExpect(status().isCreated());
    }

    @Test
    void logoutDoesNotRevokeTheTaskLink() throws Exception {
        mvc.perform(delete("/api/v1/auth/session").header(AUTHORIZATION, member)).andExpect(status().isNoContent());
        denyMember(member);
        mvc.perform(get(LINK).header(AUTHORIZATION, link)).andExpect(status().isOk());
    }

    @Test
    void revocationBlocksAllLinkRoutesButKeepsMemberSession() throws Exception {
        assertThat(tokens.revokeForTasks(Set.of(id))).isOne();
        denyLinks(410, "ACCESS_ENDED", link);
        mvc.perform(get(LIST).header(AUTHORIZATION, member)).andExpect(status().isOk());
    }

    private void denyMember(Object... headers) throws Exception {
        mvc.perform(get(LIST).header(AUTHORIZATION, headers)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
    }

    private void denyLinks(int statusCode, String code, Object... headers) throws Exception {
        for (var request : List.of(get(LINK), decision(), get(LINK + "/work"), recordRequest())) {
            mvc.perform(request.header(AUTHORIZATION, headers)).andExpect(status().is(statusCode))
                    .andExpect(jsonPath("$.code").value(code)).andExpect(header().string(CACHE_CONTROL, "no-store"));
        }
    }

    private MockHttpServletRequestBuilder recordRequest() {
        return post(LINK + "/records").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType("application/json").content("{\"type\":\"NOTE\",\"note\":\"test\"}");
    }
}
