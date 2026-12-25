package com.lifekit.backend.notification.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.notification.entity.NotificationType;
import com.lifekit.backend.notification.service.NotificationService;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(properties = {
        "spring.flyway.locations=classpath:db/migration",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///notification_jwt",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("local")
@Transactional
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS,
        scripts = {"file:db/pending/create_notification_settings.sql", "/notification/references.sql", "file:db/pending/create_notifications.sql"})
@ImportAutoConfiguration(NotificationTestSecurity.class)
class NotificationJwtTest {
    private static final String ROOT = "/api/v1/me/notifications";
    private static final String READ = ROOT + "/{id}/read";

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired NotificationService notifications;
    @Autowired JdbcTemplate jdbc;

    @DynamicPropertySource
    static void signingKey(DynamicPropertyRegistry properties) {
        String key = Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
        properties.add("LIFE_KIT_JWT_SECRET", () -> key);
    }

    @Test
    void loginScopesInboxAndRepeatedReadToOwner() throws Exception {
        var owner = login("01000000271");
        var other = login("01000000272");
        String id = notifyOwner(owner.id());
        mvc.perform(get(ROOT).header(AUTHORIZATION, other.bearer()).param("userId", owner.id().toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(put(READ, id).header(AUTHORIZATION, other.bearer()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));

        mvc.perform(get(ROOT).header(AUTHORIZATION, owner.bearer()))
                .andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].notificationId").value(id))
                .andExpect(jsonPath("$.items[0].read").value(false));
        String unread = notifications.create("another", owner.id(), NotificationType.TASK_REJECTED,
                "다른 업무 거절", "테스트", null, 4L, null);
        for (int i = 0; i < 2; i++) {
            mvc.perform(put(READ, id).header(AUTHORIZATION, owner.bearer()))
                    .andExpect(status().isNoContent()).andExpect(content().string(""));
        }
        mvc.perform(get(ROOT).header(AUTHORIZATION, owner.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].notificationId").value(unread))
                .andExpect(jsonPath("$.items[0].read").value(false))
                .andExpect(jsonPath("$.items[1].notificationId").value(id))
                .andExpect(jsonPath("$.items[1].read").value(true));
    }

    @Test
    void missingOpaqueAndExpiredCredentialsCannotReadOrChangeInbox(@Autowired JwtEncoder signer) throws Exception {
        var owner = login("01000000273");
        String id = notifyOwner(owner.id());
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer("life-kit").subject(owner.publicId())
                .audience(List.of("life-kit-member")).id(UUID.randomUUID().toString())
                .issuedAt(now.minusSeconds(4200)).expiresAt(now.minusSeconds(600)).build();
        var expired = signer.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims));

        mvc.perform(get(ROOT)).andExpect(status().isUnauthorized());
        mvc.perform(put(READ, id)).andExpect(status().isUnauthorized());
        // #29 문자 링크와 같은 형식의 임시 원문이다. 실제 발급·저장 연동은 통합 사본에서 확인한다.
        String opaque = Base64.getUrlEncoder().withoutPadding().encodeToString(new SecureRandom().generateSeed(32));
        for (String token : List.of(opaque, expired.getTokenValue())) {
            mvc.perform(get(ROOT + "/settings").header(AUTHORIZATION, "Bearer " + token))
                    .andExpect(status().isUnauthorized());
            mvc.perform(put(ROOT + "/settings").header(AUTHORIZATION, "Bearer " + token))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get(ROOT).header(AUTHORIZATION, "Bearer " + token)).andExpect(status().isUnauthorized());
            mvc.perform(put(READ, id).header(AUTHORIZATION, "Bearer " + token)).andExpect(status().isUnauthorized());
        }
        assertThat(notifications.inbox(owner.id()).items().getFirst().read()).isFalse();
    }

    @Test
    void settingsArePrivateAndPersistAcrossRepeatedWrites() throws Exception {
        var owner = login("01000000278");
        var other = login("01000000279");
        String path = ROOT + "/settings";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(put(path).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(path).header(AUTHORIZATION, owner.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.handoverEnabled").value(true))
                .andExpect(jsonPath("$.expiryEnabled").value(true));
        for (boolean expiry : List.of(false, true, true)) {
            mvc.perform(put(path).header(AUTHORIZATION, owner.bearer()).contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"handoverEnabled":false,"expiryEnabled":%s}
                                    """.formatted(expiry)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.expiryEnabled").value(expiry));
        }
        mvc.perform(get(path).header(AUTHORIZATION, owner.bearer()))
                .andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.handoverEnabled").value(false))
                .andExpect(jsonPath("$.expiryEnabled").value(true));
        mvc.perform(get(path).param("userId", owner.id().toString()).header(AUTHORIZATION, other.bearer()))
                .andExpect(jsonPath("$.handoverEnabled").value(true));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification_settings WHERE user_id = ?",
                Integer.class, owner.id())).isEqualTo(1);
    }

    @Test
    void invalidSettingsNeverDisableAlerts() throws Exception {
        var member = login("01000000280");
        for (String body : List.of("{", "{}", "null", "{\"expiryEnabled\":false}",
                "{\"handoverEnabled\":null,\"expiryEnabled\":true}",
                "{\"handoverEnabled\":true,\"expiryEnabled\":\"false\"}",
                "{\"handoverEnabled\":true,\"expiryEnabled\":false,\"userId\":1}")) {
            mvc.perform(put(ROOT + "/settings").header(AUTHORIZATION, member.bearer())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification_settings WHERE user_id = ?",
                Integer.class, member.id())).isZero();
    }

    private String notifyOwner(long userId) {
        jdbc.update("INSERT INTO handovers (id, public_id, owner_id) VALUES (4, 'ho_test', ?)", userId);
        return notifications.create("reject", userId, NotificationType.TASK_REJECTED,
                "업무 거절", "테스트", null, 4L, null);
    }

    private Member login(String phone) throws Exception {
        String password = UUID.randomUUID() + "Aa1!";
        var user = users.saveAndFlush(new User("알림 테스트", phone, encoder.encode(password),
                AccountType.GENERAL, LocalDateTime.now(ZoneOffset.UTC)));
        String response = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"%s","password":"%s"}
                                """.formatted(phone, password)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.member.userId").value(user.getPublicId()))
                .andReturn().getResponse().getContentAsString();
        return new Member(user.getId(), user.getPublicId(), "Bearer " + JsonPath.<String>read(response, "$.accessToken"));
    }

    private record Member(Long id, String publicId, String bearer) {
        @Override public String toString() { return "Member[redacted]"; }
    }
}

// #73과 #15가 등록되면 실제 체인과 검증기를 우선한다. 이 설정은 알림 HTTP 테스트에서만 사용한다.
@TestConfiguration(proxyBeanMethods = false)
class NotificationTestSecurity {
    @Bean
    @Order(2)
    @ConditionalOnMissingBean(name = "handoverMemberChain")
    SecurityFilterChain notificationTestChain(HttpSecurity http, JwtDecoder decoder) throws Exception {
        return http.securityMatcher("/api/v1/me/notifications", "/api/v1/me/notifications/*/read",
                        "/api/v1/me/notifications/settings")
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.ignoringRequestMatchers("/api/v1/me/notifications/*/read",
                        "/api/v1/me/notifications/settings"))
                .oauth2ResourceServer(server -> server.jwt(jwt -> jwt.decoder(decoder)))
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated()).build();
    }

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
