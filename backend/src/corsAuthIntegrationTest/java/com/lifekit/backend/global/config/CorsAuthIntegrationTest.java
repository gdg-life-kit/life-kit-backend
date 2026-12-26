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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///cors_auth",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "CORS_ALLOWED_ORIGINS=https://life-kit-front.vercel.app,http://localhost:5173",
        "lifekit.rate-limit.limits.link-01=2"
})
@ActiveProfiles("dev")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, statements = """
        INSERT INTO users (id, public_id, name, phone_number, account_type, created_at, updated_at)
        VALUES (11, 'user_a', '소유자', 'dummy-a', 'GENERAL', NOW(), NOW()),
               (12, 'user_b', '대리인', 'dummy-b', 'GENERAL', NOW(), NOW());
        INSERT INTO delegations (id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
        VALUES (1, 'dl_a', 11, 12, '대리인', 'ACTIVE', NOW(), NOW());
        INSERT INTO contacts (id, user_id, name, phone_number) VALUES (1, 11, '담당자', 'dummy');
        INSERT INTO handovers (id, public_id, owner_id, initiated_by, delegation_id, handover_type, situation)
        VALUES (1, 'ho_a', 11, 12, 1, 'DELEGATE', 'OTHER');
        INSERT INTO handover_recipients (id, handover_id, contact_id, recipient_name, recipient_phone_number)
        VALUES (1, 1, 1, '담당자', 'dummy');
        """)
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
                    INSERT INTO task_templates (id, public_id, user_id, contact_id, category, title)
                    VALUES (?, ?, 11, 1, 'HOME', '테스트')
                    """, task, "tk_" + task);
            jdbc.update("""
                    INSERT INTO handover_tasks (id, public_id, handover_recipient_id, task_template_id, title, status, share_until)
                    VALUES (?, ?, 1, ?, '테스트', 'PENDING', ?)
                    """, task, "ht_" + task, task, deadline);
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

            send(client, request(origin, "/auth/session").header(AUTHORIZATION, "Bearer " + jwt)
                    .DELETE().build(), origin, 204);
            assertThat(body(client, get(origin, INBOX, jwt), origin, 401).get("code").asString())
                    .isEqualTo("AUTH_REQUIRED");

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
        if (DENIED.equals(origin)) {
            assertThat(response.headers().firstValue(ACCESS_CONTROL_EXPOSE_HEADERS)).isEmpty();
        }
        return response;
    }

    private JsonNode body(HttpClient client, HttpRequest request, String origin, int status) throws Exception {
        var response = send(client, request, origin, status);
        assertThat(response.headers().firstValue(CACHE_CONTROL).orElseThrow()).contains("no-store");
        if (status == 429) {
            // 브라우저는 실제 응답에 노출된 헤더만 읽을 수 있다. CORS 설정과 제한기의 값을 함께 확인한다.
            assertThat(response.headers().allValues(RETRY_AFTER)).hasSize(1);
            assertThat(Long.parseLong(response.headers().firstValue(RETRY_AFTER).orElseThrow())).isBetween(1L, 60L);
            assertThat(response.headers().allValues(ACCESS_CONTROL_EXPOSE_HEADERS))
                    .anyMatch(value -> value.equalsIgnoreCase(RETRY_AFTER));
        }
        return JSON.readTree(response.body());
    }
}
