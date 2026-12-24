package com.lifekit.backend.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.*;

import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///cors_auth",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "CORS_ALLOWED_ORIGINS=https://life-kit-front.vercel.app,http://localhost:5173",
        "lifekit.rate-limit.limits.link-01=2"
})
@ActiveProfiles("dev")
@ImportAutoConfiguration(CorsTestDecoder.class)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/cors-auth/references.sql")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = {
        "ALTER TABLE delegations ADD public_id VARCHAR(64)",
        "ALTER TABLE handovers ADD public_id VARCHAR(64)",
        "CREATE TABLE task_templates (id BIGINT PRIMARY KEY, public_id VARCHAR(64))"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = {
        "/cors-auth/create_task_access_tokens.sql", "/cors-auth/create_notifications.sql"
})
class CorsAuthIntegrationTest {
    private static final String INBOX = "/me/notifications";
    private static final String GUEST = "/guest/request";
    private static final String DENIED = "https://life-kit-front.vercel.app.example";
    private static final JsonMapper JSON = new JsonMapper();

    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwords;
    @Autowired TaskAccessTokenService tokens;

    @DynamicPropertySource
    static void signingKey(DynamicPropertyRegistry properties) {
        String key = Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32));
        properties.add("LIFE_KIT_JWT_SECRET", () -> key);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:5173", "https://life-kit-front.vercel.app"})
    void separatesCredentialsAndExposesOnlyAllowedResponses(String origin) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            String jwt = login(client, origin);
            // Testcontainers의 업무 한 건에만 유효한 실제 토큰을 발급한다.
            long task = origin.startsWith("https") ? 2 : 1;
            var deadline = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);
            jdbc.update("""
                    INSERT INTO handover_tasks (id, public_id, handover_recipient_id, title, status, share_until)
                    VALUES (?, ?, 1, '테스트', 'PENDING', ?)
                    """, task, "ht_" + task, deadline);
            String link = tokens.issue(task, deadline).forDelivery();

            for (String path : List.of(INBOX, GUEST)) {
                var options = send(client, preflight(origin, path), origin, 200);
                assertThat(options.headers().firstValue(ACCESS_CONTROL_ALLOW_HEADERS).orElseThrow())
                        .containsIgnoringCase("authorization");
                send(client, preflight(DENIED, path), DENIED, 403);
                send(client, get(DENIED, path, path.equals(INBOX) ? jwt : link), DENIED, 403);
            }

            assertThat(body(client, get(origin, INBOX, jwt), origin, 200).get("items").isArray()).isTrue();
            assertThat(body(client, get(origin, INBOX, link), origin, 401).get("code").asString())
                    .isEqualTo("AUTH_REQUIRED");
            assertThat(body(client, get(origin, GUEST, jwt), origin, 401).get("code").asString())
                    .isEqualTo("INVALID_LINK");

            // 허용되지 않은 출처와 사전 요청은 유효한 링크의 두 번의 조회 기회를 소모하지 않는다.
            for (int i = 0; i < 2; i++) {
                assertThat(body(client, get(origin, GUEST, link), origin, 200).get("requestId").asString())
                        .isEqualTo("ht_" + task);
            }
            assertThat(body(client, get(origin, GUEST, link), origin, 429).get("code").asString())
                    .isEqualTo("TOO_MANY_REQUESTS");
            jdbc.update("UPDATE task_access_tokens SET revoked_at=UTC_TIMESTAMP(6) WHERE handover_task_id=?", task);
            assertThat(body(client, get(origin, GUEST, link), origin, 410).get("code").asString())
                    .isEqualTo("ACCESS_ENDED");
        }
    }

    private String login(HttpClient client, String origin) throws Exception {
        String password = "Test!" + UUID.randomUUID();
        String phone = "01000000695";
        jdbc.update("UPDATE users SET phone_number=?, password_hash=? WHERE id=11", phone, passwords.encode(password));
        var request = request(origin, "/auth/login").header(CONTENT_TYPE, "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(
                        Map.of("phone", phone, "password", password)))).build();
        return body(client, request, origin, 200).get("accessToken").asString();
    }

    private HttpRequest.Builder request(String origin, String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                .timeout(Duration.ofSeconds(30)).header(ORIGIN, origin);
    }

    private HttpRequest preflight(String origin, String path) {
        return request(origin, path).header(ACCESS_CONTROL_REQUEST_METHOD, "GET")
                .header(ACCESS_CONTROL_REQUEST_HEADERS, "authorization")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
    }

    private HttpRequest get(String origin, String path, String token) {
        return request(origin, path).header(AUTHORIZATION, "Bearer " + token).GET().build();
    }

    private HttpResponse<String> send(HttpClient client, HttpRequest request, String origin, int status)
            throws Exception {
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s", request.method(), request.uri().getPath()).isEqualTo(status);
        assertThat(response.headers().allValues(ACCESS_CONTROL_ALLOW_ORIGIN))
                .isEqualTo(DENIED.equals(origin) ? List.of() : List.of(origin));
        assertThat(response.headers().firstValue(ACCESS_CONTROL_ALLOW_CREDENTIALS)).isEmpty();
        assertThat(response.headers().firstValue(SET_COOKIE)).isEmpty();
        return response;
    }

    private JsonNode body(HttpClient client, HttpRequest request, String origin, int status) throws Exception {
        var response = send(client, request, origin, status);
        assertThat(response.headers().firstValue(CACHE_CONTROL).orElseThrow()).contains("no-store");
        return JSON.readTree(response.body());
    }
}

// #15의 세션 검증기가 없는 작업 공간에서만 로그인과 동일한 임시 키로 서명을 검증한다.
@TestConfiguration(proxyBeanMethods = false)
class CorsTestDecoder {
    @Bean
    @ConditionalOnMissingBean(name = "jwtDecoder")
    JwtDecoder jwtDecoder(@Value("${LIFE_KIT_JWT_SECRET}") String key) {
        var decoder = NimbusJwtDecoder.withSecretKey(
                new SecretKeySpec(Base64.getDecoder().decode(key), "HmacSHA256")).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer("life-kit"));
        return decoder;
    }
}
