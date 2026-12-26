package com.lifekit.backend.sms.sender;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.lifekit.backend.auth.service.VerificationSmsSender;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///solapi_otp",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.datasource.username=test", "spring.datasource.password=test",
        "LIFE_KIT_TERMS_VERSION=test", "LIFE_KIT_PRIVACY_VERSION=test",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "AUTH_LOCAL_TEST_ENABLED=false",
        "CORS_ALLOWED_ORIGINS=https://front.example",
        "AUTH_OTP_SECRET=${random.uuid}"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class SolapiOtpIntegrationTest {
    private static final String PHONE = "01000000832";
    private static final String NEW_PHONE = "01000000833";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired Gateway gateway;
    @MockitoBean(name = "verificationClock") Clock clock;
    private static final Instant START = Instant.parse("2026-12-25T00:00:00Z");

    @BeforeEach
    @AfterEach
    void reset() {
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(START);
        jdbc.update("DELETE FROM phone_verifications WHERE phone_number IN (?, ?)", PHONE, NEW_PHONE);
        gateway.calls.set(0);
        gateway.code.set(null);
        gateway.recipient.set(null);
        gateway.reject = false;
    }

    @Test
    void verifiesCodeAndLimitsResends() throws Exception {
        var challenge = requestCode();
        assertEquals(202, challenge.getStatus());
        assertEquals(1, gateway.calls.get());
        assertEquals(429, requestCode().getStatus());
        verify(challenge, PHONE);
        assertEquals(1, gateway.calls.get());
    }

    @Test
    void missingAccountUsesSameCooldownWithoutSending() throws Exception {
        var accepted = requestCode("PASSWORD_RESET", PHONE, null);
        assertEquals(202, accepted.getStatus());
        assertTrue(JSON.readTree(accepted.getContentAsByteArray()).has("challengeId"));
        var limited = requestCode("PASSWORD_RESET", PHONE, null);
        assertEquals(429, limited.getStatus());
        assertEquals("60", limited.getHeader("Retry-After"));
        assertEquals(0, gateway.calls.get());
    }

    @Test
    void signupPasswordResetAndPhoneChangeUseBoundProofs() throws Exception {
        String password = UUID.randomUUID() + "Aa1!";
        String next = UUID.randomUUID() + "Aa1!";
        String signup = verify(requestCode(), PHONE);
        assertEquals(201, mvc.perform(post("/api/v1/auth/signup").contentType("application/json")
                .content(JSON.writeValueAsBytes(Map.of("name", "테스트", "proofToken", signup,
                        "password", password, "termsAccepted", true, "privacyAccepted", true))))
                .andReturn().getResponse().getStatus());
        String before = login(PHONE, password);

        // 커밋 후 실패해도 동일 요청의 즉시 재시도는 발송기를 다시 호출하지 않는다.
        gateway.reject = true;
        var failed = requestCode("PASSWORD_RESET", PHONE, null);
        assertEquals(503, failed.getStatus());
        assertRetryHeaders(failed);
        var limited = requestCode("PASSWORD_RESET", PHONE, null);
        assertEquals(429, limited.getStatus());
        assertRetryHeaders(limited);
        assertEquals(2, gateway.calls.get());
        gateway.reject = false;
        when(clock.instant()).thenReturn(START.plusSeconds(60));
        String reset = verify(requestCode("PASSWORD_RESET", PHONE, null), PHONE);
        assertEquals(204, mvc.perform(post("/api/v1/auth/password-reset").contentType("application/json")
                .content(JSON.writeValueAsBytes(Map.of("proofToken", reset, "newPassword", next))))
                .andReturn().getResponse().getStatus());
        assertRevoked(before);

        assertEquals(401, requestCode("PHONE_CHANGE", NEW_PHONE, null).getStatus());
        String session = login(PHONE, next);
        String proof = verify(requestCode("PHONE_CHANGE", NEW_PHONE, session), NEW_PHONE);
        assertEquals(204, mvc.perform(put("/api/v1/me/phone").header("Authorization", session)
                .contentType("application/json")
                .content(JSON.writeValueAsBytes(Map.of("proofToken", proof, "currentPassword", next))))
                .andReturn().getResponse().getStatus());
        assertRevoked(session);
        login(NEW_PHONE, next);
        assertEquals(4, gateway.calls.get());
    }

    private void assertRetryHeaders(MockHttpServletResponse response) {
        assertEquals("60", response.getHeader("Retry-After"));
        assertEquals("https://front.example", response.getHeader("Access-Control-Allow-Origin"));
        assertTrue(response.getHeader("Access-Control-Expose-Headers").contains("Retry-After"));
    }

    private String login(String phone, String password) throws Exception {
        var response = mvc.perform(post("/api/v1/auth/login").contentType("application/json")
                .content(JSON.writeValueAsBytes(Map.of("phone", phone, "password", password))))
                .andReturn().getResponse();
        assertEquals(200, response.getStatus());
        return "Bearer " + JSON.readTree(response.getContentAsByteArray()).get("accessToken").asString();
    }

    private void assertRevoked(String session) throws Exception {
        assertEquals(401, mvc.perform(get("/api/v1/me").header("Authorization", session))
                .andReturn().getResponse().getStatus());
    }

    private String verify(MockHttpServletResponse challenge, String phone) throws Exception {
        assertEquals(202, challenge.getStatus());
        assertEquals(phone, gateway.recipient.getAndSet(null));
        var id = JSON.readTree(challenge.getContentAsByteArray()).get("challengeId").asString();
        String code = gateway.code.getAndSet(null);
        assertNotNull(code);
        var proof = mvc.perform(post("/api/v1/auth/verifications").contentType("application/json")
                .content(JSON.writeValueAsBytes(Map.of("challengeId", id, "code", code))))
                .andReturn().getResponse();
        assertEquals(200, proof.getStatus());
        String token = JSON.readTree(proof.getContentAsByteArray()).get("proofToken").asString();
        assertFalse(token.isBlank());
        return token;
    }

    @Test
    void providerFailureDoesNotTriggerAnotherSend() throws Exception {
        gateway.reject = true;
        var response = requestCode();
        assertEquals(503, response.getStatus());
        assertTrue(response.getContentAsString().contains("SMS_UNAVAILABLE"));
        assertEquals("60", response.getHeader("Retry-After"));
        assertWait(60);
        assertEquals(1, gateway.calls.get());
    }

    @Test
    void retryDelayUsesBothLimitsAndRoundsUp() throws Exception {
        var accepted = requestCode();
        assertEquals(202, accepted.getStatus());
        assertNull(accepted.getHeader("Retry-After"));
        when(clock.instant()).thenReturn(START.plusMillis(59_500));
        assertWait(1);
        for (int minute = 1; minute < 5; minute++) {
            when(clock.instant()).thenReturn(START.plusSeconds(60L * minute));
            assertEquals(202, requestCode().getStatus());
        }
        assertWait(3360);
        when(clock.instant()).thenReturn(START.plusSeconds(3599));
        assertWait(1);
        assertEquals(5, gateway.calls.get());
        when(clock.instant()).thenReturn(START.plusSeconds(3600));
        assertEquals(202, requestCode().getStatus());
        assertEquals(6, gateway.calls.get());
    }

    @Test
    void lastCooldownCanOutlastTheHourlyLimit() throws Exception {
        for (int second : new int[]{0, 60, 120, 180, 3590}) {
            when(clock.instant()).thenReturn(START.plusSeconds(second));
            assertEquals(202, requestCode().getStatus());
        }
        when(clock.instant()).thenReturn(START.plusSeconds(3600));
        assertWait(50);
        assertEquals(5, gateway.calls.get());
    }

    private void assertWait(int seconds) throws Exception {
        var response = requestCode();
        assertEquals(429, response.getStatus());
        assertEquals(Integer.toString(seconds), response.getHeader("Retry-After"));
        assertTrue(response.getContentAsString().contains("TOO_MANY_REQUESTS"));
    }

    @Test
    void fifthProviderFailureKeepsHourlyLimit() throws Exception {
        for (int minute = 0; minute < 4; minute++) {
            when(clock.instant()).thenReturn(START.plusSeconds(60L * minute));
            assertEquals(202, requestCode().getStatus());
        }
        gateway.reject = true;
        when(clock.instant()).thenReturn(START.plusSeconds(240));
        var failed = requestCode();
        assertEquals(503, failed.getStatus());
        assertEquals("3360", failed.getHeader("Retry-After"));
        when(clock.instant()).thenReturn(START.plusSeconds(250));
        assertWait(3350);
        assertEquals(5, gateway.calls.get());
    }

    private MockHttpServletResponse requestCode() throws Exception {
        return requestCode("SIGNUP", PHONE, null);
    }

    private MockHttpServletResponse requestCode(String purpose, String phone, String bearer) throws Exception {
        var request = post("/api/v1/auth/challenges").contentType("application/json")
                .header("Origin", "https://front.example")
                .content(JSON.writeValueAsBytes(Map.of("purpose", purpose, "phone", phone)));
        if (bearer != null) request.header("Authorization", bearer);
        return mvc.perform(request).andReturn().getResponse();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class LoopbackConfig {
        @Bean Gateway gateway() throws IOException {
            return new Gateway();
        }

        // 실제 발송 빈은 test 프로필에서 제외하고, 전송 대상만 루프백으로 고정한다.
        @Bean @Primary
        VerificationSmsSender.Live verificationSender(Gateway gateway) {
            return new SolapiConfiguration().verificationSender(gateway.client, PHONE, PHONE + "," + NEW_PHONE);
        }
    }

    static final class Gateway implements AutoCloseable {
        final AtomicReference<String> code = new AtomicReference<>();
        final AtomicReference<String> recipient = new AtomicReference<>();
        final AtomicInteger calls = new AtomicInteger();
        final HttpServer server;
        final SolapiClient client;
        volatile boolean reject;

        Gateway() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/messages/v4/send-many/detail", exchange -> {
                try (exchange) {
                    calls.incrementAndGet();
                    var items = JSON.readTree(exchange.getRequestBody().readAllBytes()).get("messages");
                    var first = items.get(0);
                    var match = Pattern.compile("[0-9]{6}").matcher(first.get("text").asString());
                    if (items.size() == 1 && "SMS".equals(first.get("type").asString())
                            && !reject && match.find()) {
                        recipient.set(first.get("to").asString());
                        code.set(match.group());
                    }
                    var reply = JSON.writeValueAsBytes(Map.of("failedMessageList", List.of(),
                            "groupInfo", Map.of("groupId", "G1", "status", "SENDING",
                                    "count", Map.of("registeredSuccess", 1, "registeredFailed", 0))));
                    exchange.sendResponseHeaders(reject ? 503 : 200, reply.length);
                    exchange.getResponseBody().write(reply);
                }
            });
            server.start();
            client = new SolapiClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                    "testKey", UUID.randomUUID().toString(), Duration.ofSeconds(4));
        }

        @Override
        public void close() {
            server.stop(0);
            client.close();
        }
    }
}
