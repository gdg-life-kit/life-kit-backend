package com.lifekit.backend.global.config;

import static org.springframework.http.HttpHeaders.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.security.Principal;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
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
@ImportAutoConfiguration(LoginTestDecoder.class)
class LoginJwtSecurityTest {

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired ApplicationContext context;

    @DynamicPropertySource
    static void signingKey(DynamicPropertyRegistry properties) {
        String key = Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
        properties.add("LIFE_KIT_JWT_SECRET", () -> key);
    }

    // 업무 컨트롤러가 함께 등록되더라도 테스트 요청에서만 인증 주체를 반환한다.
    @TestComponent
    @RestController
    static class MemberProbe {
        @RequestMapping(value = {"/api/v1/handovers", "/api/v1/me/notifications/nt_test/read",
                "/api/v1/me/notifications/settings", "/api/v1/me/access-logs"},
                params = "securityProbe")
        String subject(Principal principal) {
            return principal.getName();
        }
    }

    @ParameterizedTest
    @CsvSource({"other-service,life-kit-member,3600", "life-kit,other-client,3600", "life-kit,life-kit-member,-600"})
    void rejectsSignedTokenWithInvalidIssuerAudienceOrExpiry(String issuer, String audience, long expiresIn,
            @Autowired JwtEncoder signer) throws Exception {
        String userId = users.saveAndFlush(new User("인증 테스트", "01000000732",
                encoder.encode(UUID.randomUUID().toString()), AccountType.GENERAL,
                LocalDateTime.now(ZoneOffset.UTC))).getPublicId();
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer(issuer).subject(userId).audience(List.of(audience))
                .id(UUID.randomUUID().toString()).issuedAt(now.minusSeconds(900))
                .expiresAt(now.plusSeconds(expiresIn)).build();
        var token = signer.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims));

        mvc.perform(get("/api/v1/handovers").param("securityProbe", "")
                        .header(AUTHORIZATION, "Bearer " + token.getTokenValue()))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"))
                .andExpect(header().string(CACHE_CONTROL, "no-store"));
    }

    @Test
    void loginAuthenticatesMemberReadsAndWritesButNotGuestRequests() throws Exception {
        String password = UUID.randomUUID() + "Aa1!";
        String phone = "01000000731";
        User user = users.saveAndFlush(new User("인증 테스트", phone, encoder.encode(password),
                AccountType.GENERAL, LocalDateTime.now(ZoneOffset.UTC)));

        String response = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"%s","password":"%s"}
                                """.formatted(phone, password)))
                .andExpect(status().isOk())
                .andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.member.userId").value(user.getPublicId()))
                .andReturn().getResponse().getContentAsString();
        String bearer = "Bearer " + JsonPath.<String>read(response, "$.accessToken");

        mvc.perform(get("/api/v1/handovers").param("securityProbe", "").header(AUTHORIZATION, bearer))
                .andExpect(status().isOk()).andExpect(content().string(user.getPublicId()));
        mvc.perform(put("/api/v1/me/notifications/nt_test/read").param("securityProbe", "")
                        .header(AUTHORIZATION, bearer))
                .andExpect(status().isOk()).andExpect(content().string(user.getPublicId()));

        for (var request : List.of(get("/api/v1/me/notifications/settings"),
                put("/api/v1/me/notifications/settings"), get("/api/v1/me/access-logs"))) {
            mvc.perform(request.param("securityProbe", "").header(AUTHORIZATION, bearer))
                    .andExpect(status().isOk()).andExpect(content().string(user.getPublicId()));
        }

        // #29 연동 전에는 체인에서 차단하고, 연동 후에는 문자 링크 인증에서 거절한다.
        mvc.perform(get("/api/v1/guest/request").header(AUTHORIZATION, bearer))
                .andExpect(status().is(context.containsBean("taskLinkWebConfig") ? 401 : 403));
        mvc.perform(get("/api/v1/handovers").param("securityProbe", ""))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
    }
}

// #15의 실제 검증기가 등록되면 해당 빈을 우선한다. 세션 회수 로직은 흉내 내지 않는다.
@TestConfiguration(proxyBeanMethods = false)
class LoginTestDecoder {
    @Bean
    @ConditionalOnMissingBean(name = "jwtDecoder")
    JwtDecoder jwtDecoder(@Value("${LIFE_KIT_JWT_SECRET}") String key) {
        var decoder = NimbusJwtDecoder.withSecretKey(
                new SecretKeySpec(Base64.getDecoder().decode(key), "HmacSHA256")).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer("life-kit"),
                new JwtClaimValidator<List<String>>("aud",
                        audience -> audience != null && audience.contains("life-kit-member"))));
        return decoder;
    }
}
