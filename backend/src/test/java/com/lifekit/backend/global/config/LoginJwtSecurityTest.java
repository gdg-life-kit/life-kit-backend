package com.lifekit.backend.global.config;

import static org.springframework.http.HttpHeaders.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.security.Principal;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("local")
@Transactional
@EnabledIfEnvironmentVariable(named = "TEST_DB_URL", matches = "jdbc:mysql://[^/]+/life_kit_test(?:\\?.*)?")
@Import(LoginJwtSecurityTest.MemberProbe.class)
class LoginJwtSecurityTest {

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired ApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;

    @DynamicPropertySource
    static void signingKey(DynamicPropertyRegistry properties) {
        String key = Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
        properties.add("LIFE_KIT_JWT_SECRET", () -> key);
    }

    // 업무 컨트롤러가 함께 등록되더라도 테스트 요청에서만 인증 주체를 반환한다.
    @TestComponent
    @RestController
    static class MemberProbe {
        @RequestMapping(value = {"/api/v1/handovers", "/api/v1/handovers/ho_test",
                "/api/v1/handovers/ho_test/end", "/api/v1/delegations/dl_test/tasks",
                "/api/v1/delegations/dl_test/handovers", "/api/v1/me/notifications",
                "/api/v1/me/notifications/nt_test/read",
                "/api/v1/me/notifications/settings", "/api/v1/me/access-logs",
                "/api/v1/me", "/api/v1/me/password", "/api/v1/me/phone",
                "/api/v1/me/tasks/tk_test/delegate-permission"},
                params = "securityProbe")
        String subject(Principal principal) {
            return principal.getName();
        }

        // #29만 연결한 단계에서도 실제 MVC 인터셉터를 거친다. 인증 누락 시 성공 응답으로 테스트가 실패한다.
        @RequestMapping(value = "/api/v1/guest/request", params = "securityProbe")
        String linkProbe() {
            return "unexpected";
        }

        @RequestMapping(value = "/api/v1/auth/password-reset", params = "securityProbe")
        String reset() {
            return "reset";
        }
    }

    @Test
    void onlyResetPostIsPublicAndMemberWritesRequireBearer() throws Exception {
        mvc.perform(post("/api/v1/auth/password-reset").param("securityProbe", ""))
                .andExpect(status().isOk()).andExpect(content().string("reset"));
        mvc.perform(get("/api/v1/auth/password-reset").param("securityProbe", ""))
                .andExpect(status().isUnauthorized());
        for (var request : memberRoutes()) {
            mvc.perform(request.param("securityProbe", ""))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        }
    }

    @ParameterizedTest
    @CsvSource({"other-service,life-kit-member,3600", "life-kit,other-client,3600", "life-kit,life-kit-member,-600"})
    void rejectsSignedTokenWithInvalidIssuerAudienceOrExpiry(String issuer, String audience, long expiresIn,
            @Autowired JwtEncoder signer, @Autowired JwtDecoder decoder) throws Exception {
        String password = UUID.randomUUID() + "Aa1!";
        String userId = users.saveAndFlush(new User("인증 테스트", "01000000732",
                encoder.encode(password), AccountType.GENERAL,
                LocalDateTime.now(ZoneOffset.UTC))).getPublicId();
        Instant now = Instant.now();
        // 정상 로그인에서 회원 버전을 포함한 나머지 클레임을 유지해 검증 원인을 분리한다.
        String bearer = login("01000000732", password, userId);
        var valid = decoder.decode(bearer.substring("Bearer ".length()));
        var claims = JwtClaimsSet.builder().claims(values -> values.putAll(valid.getClaims()))
                .issuer(issuer).audience(List.of(audience))
                .id(UUID.randomUUID().toString()).issuedAt(now.minusSeconds(900))
                .expiresAt(now.plusSeconds(expiresIn)).build();
        var token = signer.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims));

        mvc.perform(get("/api/v1/handovers").param("securityProbe", "")
                        .header(AUTHORIZATION, "Bearer " + token.getTokenValue()))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"))
                .andExpect(header().string(CACHE_CONTROL, "no-store"));
    }

    @Test
    void logoutRevokesOnlyTheCurrentSessionAcrossMemberRoutes() throws Exception {
        String password = UUID.randomUUID() + "Aa1!";
        String phone = "01000000731";
        User user = users.saveAndFlush(new User("인증 테스트", phone, encoder.encode(password),
                AccountType.GENERAL, LocalDateTime.now(ZoneOffset.UTC)));
        String first = login(phone, password, user.getPublicId());
        String second = login(phone, password, user.getPublicId());
        assertMemberRoutes(first, user.getPublicId());
        for (var request : memberRoutes()) {
            mvc.perform(request.param("securityProbe", "").header(AUTHORIZATION, first, second))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        }
        // 같은 경로라도 명세에 없는 조회 메서드는 정상 회원에게도 허용하지 않는다.
        mvc.perform(get("/api/v1/me/tasks/tk_test/delegate-permission")
                        .param("securityProbe", "").header(AUTHORIZATION, first))
                .andExpect(status().isForbidden());

        mvc.perform(delete("/api/v1/auth/session").header(AUTHORIZATION, first))
                .andExpect(status().isNoContent());
        assertRejected(first);
        assertMemberRoutes(second, user.getPublicId());

        // 회원 JWT는 문자 링크 인증을 대체할 수 없다.
        mvc.perform(get("/api/v1/guest/request").param("securityProbe", "").header(AUTHORIZATION, second))
                .andExpect(status().is(context.containsBean("taskLinkWebConfig") ? 401 : 403));
        mvc.perform(get("/api/v1/handovers").param("securityProbe", ""))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
    }

    @Test
    void withdrawalRejectsAnAlreadyIssuedLoginToken() throws Exception {
        String password = UUID.randomUUID() + "Aa1!";
        String phone = "01000000733";
        User user = users.saveAndFlush(new User("인증 테스트", phone, encoder.encode(password),
                AccountType.GENERAL, LocalDateTime.now(ZoneOffset.UTC)));
        String bearer = login(phone, password, user.getPublicId());
        assertMemberRoutes(bearer, user.getPublicId());
        jdbc.update("UPDATE users SET status = 'WITHDRAWN' WHERE id = ?", user.getId());
        // 직접 갱신한 상태를 다음 요청의 회원 조회에서 다시 읽도록 한다.
        entityManager.clear();
        assertRejected(bearer);
    }

    private String login(String phone, String password, String userId) throws Exception {
        String response = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"%s","password":"%s"}
                                """.formatted(phone, password)))
                .andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.member.userId").value(userId))
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonPath.<String>read(response, "$.accessToken");
    }

    private List<MockHttpServletRequestBuilder> memberRoutes() {
        return List.of(get("/api/v1/delegations/dl_test/tasks"), post("/api/v1/delegations/dl_test/handovers"),
                get("/api/v1/handovers"), get("/api/v1/handovers/ho_test"), post("/api/v1/handovers/ho_test/end"),
                get("/api/v1/me/notifications"), put("/api/v1/me/notifications/nt_test/read"),
                get("/api/v1/me/notifications/settings"), put("/api/v1/me/notifications/settings"),
                get("/api/v1/me/access-logs"), put("/api/v1/me"), delete("/api/v1/me"),
                put("/api/v1/me/password"), put("/api/v1/me/phone"),
                put("/api/v1/me/tasks/tk_test/delegate-permission"));
    }

    private void assertMemberRoutes(String bearer, String userId) throws Exception {
        for (var request : memberRoutes()) {
            mvc.perform(request.param("securityProbe", "").header(AUTHORIZATION, bearer))
                    .andExpect(status().isOk()).andExpect(content().string(userId));
        }
    }

    private void assertRejected(String bearer) throws Exception {
        for (var request : memberRoutes()) {
            mvc.perform(request.param("securityProbe", "").header(AUTHORIZATION, bearer))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"))
                    .andExpect(header().string(WWW_AUTHENTICATE, "Bearer"))
                    .andExpect(header().string(CACHE_CONTROL, "no-store"));
        }
    }
}
