package com.lifekit.backend.security;

import static com.lifekit.backend.tasklink.service.TaskLinkAction.*;
import static com.lifekit.backend.tasklink.web.TaskLinkWebConfig.CREDENTIAL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.HttpHeaders.CACHE_CONTROL;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskLinkCredential;
import java.security.Principal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///link_boundary",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(LinkBoundaryTest.Probe.class)
@Transactional
@Sql("/tasklink/tasks.sql")
class LinkBoundaryTest {

    private static final String LINK = "/api/v1/guest/request";
    private static final String MEMBER = "/api/v1/handovers";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired TaskAccessTokenService tokens;
    private String jwt;
    private String link;

    @BeforeEach
    void loginAndIssue(@Autowired PasswordEncoder encoder, @Autowired JsonMapper json) throws Exception {
        String password = UUID.randomUUID() + "Aa1!";
        String phone = "01000000734";
        db.update("UPDATE users SET phone_number=?, password_hash=? WHERE id=11", phone, encoder.encode(password));
        var login = mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("phone", phone, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse();
        jwt = "Bearer " + json.readTree(login.getContentAsByteArray()).get("accessToken").asString();
        var deadline = LocalDateTime.now(ZoneOffset.UTC).plusHours(1).withNano(0);
        db.update("UPDATE handover_tasks SET share_until=? WHERE id=1", deadline);
        link = "Bearer " + tokens.issue(1, deadline).forDelivery();
    }

    @Test
    void credentialsAreNotInterchangeable() throws Exception {
        mvc.perform(get(MEMBER).header(AUTHORIZATION, jwt)).andExpect(status().isOk())
                .andExpect(content().string("u_owner"));
        denyMember(link);
        denyLinks(401, "INVALID_LINK", jwt);
        denyLinks(401, "INVALID_LINK", "Bearer " + "a".repeat(43));
    }

    @Test
    void duplicateHeadersAreRejectedInEitherOrder() throws Exception {
        denyMember(jwt, link);
        denyMember(link, jwt);
        denyLinks(401, "INVALID_LINK", jwt, link);
        denyLinks(401, "INVALID_LINK", link, jwt);
    }

    @Test
    void linkUsesTaskPermissionsWithoutMemberAuthentication() throws Exception {
        mvc.perform(get(LINK).header(AUTHORIZATION, link)).andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, "no-store")).andExpect(content().string("1"));
        mvc.perform(post(LINK + "/decision").header(AUTHORIZATION, link)).andExpect(status().isOk());
        mvc.perform(get(LINK + "/work").header(AUTHORIZATION, link)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("REQUEST_FORBIDDEN"));
        db.update("UPDATE handover_tasks SET status='ACCEPTED' WHERE id=1");
        mvc.perform(get(LINK + "/work").header(AUTHORIZATION, link)).andExpect(status().isOk());
        mvc.perform(post(LINK + "/records").header(AUTHORIZATION, link)).andExpect(status().isOk());
    }

    @Test
    void logoutDoesNotRevokeTheTaskLink() throws Exception {
        mvc.perform(delete("/api/v1/auth/session").header(AUTHORIZATION, jwt)).andExpect(status().isNoContent());
        denyMember(jwt);
        mvc.perform(get(LINK).header(AUTHORIZATION, link)).andExpect(status().isOk());
    }

    @Test
    void revocationBlocksAllLinkRoutesButKeepsMemberSession() throws Exception {
        assertThat(tokens.revokeForTasks(Set.of(1L))).isOne();
        denyLinks(410, "ACCESS_ENDED", link);
        mvc.perform(get(MEMBER).header(AUTHORIZATION, jwt)).andExpect(status().isOk());
    }

    private void denyMember(Object... headers) throws Exception {
        mvc.perform(get(MEMBER).header(AUTHORIZATION, headers)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
    }

    private void denyLinks(int statusCode, String code, Object... headers) throws Exception {
        for (var request : List.of(get(LINK), post(LINK + "/decision"), get(LINK + "/work"), post(LINK + "/records"))) {
            mvc.perform(request.header(AUTHORIZATION, headers)).andExpect(status().is(statusCode))
                    .andExpect(jsonPath("$.code").value(code)).andExpect(header().string(CACHE_CONTROL, "no-store"));
        }
    }

    // 업무 컨트롤러만 대체한다. 인증은 실제 필터, 인터셉터와 #29 권한 서비스를 거친다.
    @TestComponent
    @RestController
    static class Probe {
        @Autowired TaskAccessTokenService service;

        @GetMapping(MEMBER)
        String member(Principal principal) {
            return principal.getName();
        }

        @GetMapping(LINK)
        long preview(@RequestAttribute(CREDENTIAL) TaskLinkCredential credential, Principal principal) {
            assertThat(principal).isNull();
            return service.authorizeRequest(credential, PREVIEW).access().handoverTaskId();
        }

        @PostMapping(LINK + "/decision")
        void decision(@RequestAttribute(CREDENTIAL) TaskLinkCredential credential) {
            service.authorizeRequest(credential, ACCEPT);
        }

        @GetMapping(LINK + "/work")
        void work(@RequestAttribute(CREDENTIAL) TaskLinkCredential credential) {
            service.authorizeRequest(credential, READ_WORK);
        }

        @PostMapping(LINK + "/records")
        void record(@RequestAttribute(CREDENTIAL) TaskLinkCredential credential) {
            service.authorizeRequest(credential, WRITE_RECORD);
        }
    }
}
