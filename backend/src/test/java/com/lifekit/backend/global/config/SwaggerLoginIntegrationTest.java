package com.lifekit.backend.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "server.address=127.0.0.1",
        "AUTH_LOCAL_TEST_ENABLED=true",
        "AUTH_LOCAL_TEST_PHONE=01000000760",
        "AUTH_LOCAL_TEST_CODE=760001",
        "AUTH_OTP_SECRET=${random.uuid}",
        "LIFE_KIT_TERMS_VERSION=test-terms",
        "LIFE_KIT_PRIVACY_VERSION=test-privacy"
})
@ActiveProfiles("local")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@EnabledIfEnvironmentVariable(named = "TEST_DB_URL", matches = "jdbc:mysql://[^/]+/life_kit_test(?:\\?.*)?")
@Transactional
class SwaggerLoginIntegrationTest {

    @Autowired MockMvc mvc;
    private final JsonMapper json = new JsonMapper();

    @Test
    void challengeErrorsDocumentRetryAfter() throws Exception {
        var spec = contract();
        var responses = spec.at("/paths/~1auth~1challenges/post/responses");
        for (String status : new String[]{"429", "503"}) {
            var delay = responses.at("/" + status + "/headers/Retry-After/schema");
            assertThat(delay.path("type").asString()).isEqualTo("integer");
            assertThat(delay.path("minimum").asInt(-1)).isEqualTo("429".equals(status) ? 1 : 0);
        }
        assertThat(responses.at("/202/headers/Retry-After").isMissingNode()).isTrue();
        var codes = spec.at("/components/schemas/ApiError/properties/code/enum");
        assertThat(codes.valueStream().map(code -> code.asString()).toList()).contains("SMS_UNAVAILABLE");
    }

    @Test
    void onlyRateLimitedHandoverAndLinkOperationsUseTheNewDelayContract() throws Exception {
        var spec = contract();
        var ref = "#/components/responses/E429_RATE_LIMITED";
        for (String operation : new String[]{
                "~1delegations~1{delegationId}~1handovers/post",
                "~1guest~1request/get", "~1guest~1request~1decision/post", "~1guest~1request~1records/post"}) {
            assertThat(spec.at("/paths/" + operation + "/responses/429/$ref").asString()).isEqualTo(ref);
        }
        var delay = spec.at("/components/responses/E429_RATE_LIMITED/headers/Retry-After/schema");
        assertThat(delay.path("type").asString()).isEqualTo("integer");
        assertThat(delay.path("minimum").asInt()).isEqualTo(1);
        assertThat(spec.at("/paths/~1guest~1request~1work/get/responses/429").isMissingNode()).isTrue();
        assertThat(spec.at("/components/responses/E429_TOO_MANY_REQUESTS/headers/Retry-After")
                .isMissingNode()).isTrue();
    }

    @Test
    void signsUpAndLogsInWithThePublishedContract() throws Exception {
        var spec = contract();
        String base = spec.at("/servers/0/url").asString();
        var login = spec.at("/paths/~1auth~1login/post");
        assertThat(login.get("operationId").asString()).isEqualTo("login");
        assertThat(login.get("security").isArray()).isTrue();
        assertThat(login.get("security").isEmpty()).isTrue();
        assertThat(login.at("/requestBody/content/application~1json/schema/$ref").asString())
                .isEqualTo("#/components/schemas/Login");
        assertThat(login.at("/responses/200/content/application~1json/schema/$ref").asString())
                .isEqualTo("#/components/schemas/Session");

        // 로컬 인증 모드와 롤백 트랜잭션으로 실제 문자 발송과 가입 데이터 잔존을 방지한다.
        String phone = "01000000760";
        String password = "Test!" + UUID.randomUUID();
        var challenge = send(base + "/auth/challenges", Map.of("phone", phone, "purpose", "SIGNUP"), 202);
        var proof = send(base + "/auth/verifications", Map.of(
                "challengeId", challenge.get("challengeId").asString(), "code", "760001"), 200);
        var profile = send(base + "/auth/signup", Map.of(
                "name", "테스트", "proofToken", proof.get("proofToken").asString(),
                "password", password, "termsAccepted", true, "privacyAccepted", true), 201);

        var schemas = spec.at("/components/schemas");
        var credentials = Map.of("phone", phone, "password", password);
        assertThat(schemas.at("/Login/properties").propertyNames())
                .containsExactlyInAnyOrderElementsOf(credentials.keySet());
        var session = send(base + "/auth/login", credentials, 200);
        assertThat(session.propertyNames()).containsExactlyInAnyOrderElementsOf(
                schemas.at("/Session/properties").propertyNames());
        assertThat(session.get("member").propertyNames()).containsExactlyInAnyOrderElementsOf(
                schemas.at("/Profile/properties").propertyNames());
        assertThat(session.get("member")).isEqualTo(profile);
        assertThat(session.at("/member/phoneMasked").asString()).isEqualTo("010-****-0760");
        assertThat(session.get("accessToken").asString().split("\\.").length).isEqualTo(3);
        assertThat(OffsetDateTime.parse(session.get("expiresAt").asString())).isAfter(OffsetDateTime.now());

        var me = spec.at("/paths/~1me/get/responses");
        var logout = spec.at("/paths/~1auth~1session/delete/responses");
        assertThat(me.at("/200/content/application~1json/schema/$ref").asString())
                .isEqualTo("#/components/schemas/Profile");
        assertThat(logout.has("204")).isTrue();
        String first = "Bearer " + session.get("accessToken").asString();
        String second = "Bearer " + send(base + "/auth/login", credentials, 200).get("accessToken").asString();
        assertUnauthorized(get(base + "/me"), me);
        assertProfile(base, first, profile);
        mvc.perform(delete(base + "/auth/session").header("Authorization", first))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(content().string(""));

        // 같은 회원의 다른 세션과 공개 문서에는 로그아웃의 영향이 없어야 한다.
        assertUnauthorized(get(base + "/me").header("Authorization", first), me);
        assertUnauthorized(delete(base + "/auth/session").header("Authorization", first), logout);
        assertProfile(base, second, profile);
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
    }

    private void assertProfile(String base, String bearer, JsonNode profile) throws Exception {
        var result = mvc.perform(get(base + "/me").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn().getResponse();
        assertThat(json.readTree(result.getContentAsByteArray())).isEqualTo(profile);
    }

    private void assertUnauthorized(MockHttpServletRequestBuilder request, JsonNode responses) throws Exception {
        var result = mvc.perform(request)
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"))
                .andReturn().getResponse();
        assertError(responses, 401, json.readTree(result.getContentAsByteArray()));
    }

    @Test
    void rejectsInvalidLoginWithoutReturningCredentials() throws Exception {
        var spec = contract();
        var responses = spec.at("/paths/~1auth~1login/post/responses");
        String url = spec.at("/servers/0/url").asString() + "/auth/login";
        assertError(responses, 400, send(url, Map.of(), 400));
        var request = Map.of("phone", "01000000761", "password", "Test!" + UUID.randomUUID());
        // 성공 시나리오와 번호를 분리해 테스트 순서와 무관하게 여섯 번째 요청을 확인한다.
        for (int i = 0; i < 5; i++) {
            assertError(responses, 401, send(url, request, 401));
        }
        assertError(responses, 429, send(url, request, 429));
    }

    private void assertError(JsonNode responses, int status, JsonNode error) {
        assertThat(responses.get(String.valueOf(status)).get("$ref").asString())
                .isEqualTo("#/components/responses/E" + status + "_" + error.get("code").asString());
        assertThat(error.propertyNames()).containsExactlyInAnyOrder("code", "message", "traceId");
    }

    private JsonNode contract() throws Exception {
        return json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray());
    }

    private JsonNode send(String url, Map<String, ?> body, int expected) throws Exception {
        return json.readTree(mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(body)))
                .andExpect(status().is(expected))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn().getResponse().getContentAsByteArray());
    }
}
