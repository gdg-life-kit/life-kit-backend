package com.lifekit.backend.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.*;

import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "CORS_ALLOWED_ORIGINS=https://life-kit-front.vercel.app,http://localhost:5173",
        "CORS_MAX_AGE=600"
})
@ActiveProfiles("dev")
@EnabledIfEnvironmentVariable(named = "TEST_DB_URL", matches = "jdbc:mysql://[^/]+/life_kit_test(?:\\?.*)?")
class LoginCorsIntegrationTest {

    private static final String LOCAL = "http://localhost:5173";
    private static final String FRONT = "https://life-kit-front.vercel.app";
    private static final JsonMapper JSON = new JsonMapper();

    @Value("${local.server.port}") int port;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;

    @ParameterizedTest
    @CsvSource({LOCAL + ",01000000691", FRONT + ",01000000692"})
    void exposesLoginAndErrorsWithoutCookies(String origin, String phone) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var preflight = client.send(preflight(origin), HttpResponse.BodyHandlers.discarding());
            assertCors(preflight, origin, 200);
            assertThat(preflight.headers().firstValue(ACCESS_CONTROL_ALLOW_METHODS).orElseThrow())
                    .contains("POST");
            assertThat(preflight.headers().firstValue(ACCESS_CONTROL_ALLOW_HEADERS).orElseThrow())
                    .containsIgnoringCase("content-type");
            assertThat(preflight.headers().firstValue(ACCESS_CONTROL_MAX_AGE)).contains("600");

            // 실제 HTTP 요청은 별도 트랜잭션에서 처리되므로 생성한 테스트 회원만 직접 정리한다.
            String password = "Test!" + UUID.randomUUID();
            var member = users.saveAndFlush(new User("테스트", phone, encoder.encode(password),
                    AccountType.GENERAL, LocalDateTime.now(ZoneOffset.UTC)));
            try {
                var session = login(client, origin, Map.of("phone", phone, "password", password), 200);
                assertThat(session.at("/member/userId").asString()).isEqualTo(member.getPublicId());
                assertThat(session.get("accessToken").asString().isBlank()).isFalse();
                assertThat(login(client, origin, Map.of(), 400).get("code").asString())
                        .isEqualTo("INVALID_INPUT");
                assertThat(login(client, origin, Map.of("phone", phone, "password", password + "!"), 401)
                        .get("code").asString()).isEqualTo("INVALID_CREDENTIALS");
            } finally {
                users.deleteById(member.getId());
            }
        }
    }

    @ParameterizedTest
    @CsvSource({LOCAL + ",01000000696", FRONT + ",01000000697"})
    void revokesOnlyTheSelectedSession(String origin, String phone) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var preflight = request(origin, "/auth/session")
                    .header(ACCESS_CONTROL_REQUEST_METHOD, "DELETE")
                    .header(ACCESS_CONTROL_REQUEST_HEADERS, "authorization")
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
            var allowed = client.send(preflight, HttpResponse.BodyHandlers.discarding());
            assertCors(allowed, origin, 200);
            assertThat(allowed.headers().firstValue(ACCESS_CONTROL_ALLOW_METHODS).orElseThrow()).contains("DELETE");
            assertThat(allowed.headers().firstValue(ACCESS_CONTROL_ALLOW_HEADERS).orElseThrow())
                    .containsIgnoringCase("authorization");

            String password = "Test!" + UUID.randomUUID();
            var member = users.saveAndFlush(new User("테스트", phone, encoder.encode(password),
                    AccountType.GENERAL, LocalDateTime.now(ZoneOffset.UTC)));
            try {
                var credentials = Map.of("phone", phone, "password", password);
                String first = "Bearer " + login(client, origin, credentials, 200).get("accessToken").asString();
                String second = "Bearer " + login(client, origin, credentials, 200).get("accessToken").asString();
                var logout = request(origin, "/auth/session").header(AUTHORIZATION, first).DELETE().build();

                // 허용되지 않은 출처의 로그아웃은 서버의 세션 상태도 바꾸지 않아야 한다.
                var denied = client.send(request("http://localhost:8081", "/auth/session")
                        .header(AUTHORIZATION, first).DELETE().build(), HttpResponse.BodyHandlers.discarding());
                assertThat(denied.statusCode()).isEqualTo(403);
                assertThat(denied.headers().firstValue(ACCESS_CONTROL_ALLOW_ORIGIN)).isEmpty();
                assertProfile(client, origin, first, member.getPublicId());

                var result = client.send(logout, HttpResponse.BodyHandlers.ofString());
                assertCors(result, origin, 204);
                assertThat(result.body()).isEmpty();
                for (var req : new HttpRequest[]{request(origin, "/me").header(AUTHORIZATION, first).GET().build(),
                        logout, request(origin, "/me").GET().build()}) {
                    var rejected = client.send(req, HttpResponse.BodyHandlers.ofString());
                    assertCors(rejected, origin, 401);
                    assertThat(rejected.headers().firstValue(WWW_AUTHENTICATE)).contains("Bearer");
                    assertThat(rejected.headers().firstValue(CACHE_CONTROL).orElseThrow()).contains("no-store");
                    assertThat(JSON.readTree(rejected.body()).get("code").asString()).isEqualTo("AUTH_REQUIRED");
                }
                assertProfile(client, origin, second, member.getPublicId());
            } finally {
                users.deleteById(member.getId());
            }
        }
    }

    private void assertProfile(HttpClient client, String origin, String bearer, String memberId) throws Exception {
        var response = client.send(request(origin, "/me").header(AUTHORIZATION, bearer).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertCors(response, origin, 200);
        assertThat(JSON.readTree(response.body()).get("userId").asString()).isEqualTo(memberId);
    }

    @Test
    void changingOriginDoesNotResetTheLoginLimit() throws Exception {
        var credentials = Map.of("phone", "01000000693", "password", "Test!" + UUID.randomUUID());
        try (var client = HttpClient.newHttpClient()) {
            for (int i = 0; i < 5; i++) {
                login(client, LOCAL, credentials, 401);
            }
            assertThat(login(client, FRONT, credentials, 429).get("code").asString())
                    .isEqualTo("TOO_MANY_REQUESTS");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8081", "https://life-kit-front.vercel.app.example"})
    void blocksUnlistedOriginsBeforeLogin(String origin) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            for (var request : new HttpRequest[]{preflight(origin), post(origin, Map.of())}) {
                var response = client.send(request, HttpResponse.BodyHandlers.discarding());
                assertThat(response.statusCode()).isEqualTo(403);
                assertThat(response.headers().firstValue(ACCESS_CONTROL_ALLOW_ORIGIN)).isEmpty();
                assertThat(response.headers().firstValue(ACCESS_CONTROL_ALLOW_CREDENTIALS)).isEmpty();
            }
        }
    }

    private HttpRequest.Builder request(String origin) {
        return request(origin, "/auth/login");
    }

    private HttpRequest.Builder request(String origin, String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                .timeout(Duration.ofSeconds(30)).header(ORIGIN, origin);
    }

    private HttpRequest preflight(String origin) {
        return request(origin).header(ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(ACCESS_CONTROL_REQUEST_HEADERS, "content-type")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
    }

    private HttpRequest post(String origin, Map<String, String> payload) {
        return request(origin).header(CONTENT_TYPE, "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(payload))).build();
    }

    private JsonNode login(HttpClient client, String origin, Map<String, String> payload, int status)
            throws Exception {
        var response = client.send(post(origin, payload), HttpResponse.BodyHandlers.ofString());
        assertCors(response, origin, status);
        assertThat(response.headers().firstValue(CACHE_CONTROL).orElseThrow()).contains("no-store");
        var body = JSON.readTree(response.body());
        assertThat(body.has("accessToken")).isEqualTo(status == 200);
        return body;
    }

    private void assertCors(HttpResponse<?> response, String origin, int status) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().allValues(ACCESS_CONTROL_ALLOW_ORIGIN)).containsExactly(origin);
        assertThat(response.headers().allValues(ACCESS_CONTROL_EXPOSE_HEADERS)).containsExactly(RETRY_AFTER);
        assertThat(response.headers().firstValue(ACCESS_CONTROL_ALLOW_CREDENTIALS)).isEmpty();
        assertThat(response.headers().firstValue(SET_COOKIE)).isEmpty();
    }
}
