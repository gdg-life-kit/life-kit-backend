package com.lifekit.backend.sms.sender;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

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
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "LIFE_KIT_TERMS_VERSION=demo",
        "LIFE_KIT_PRIVACY_VERSION=demo",
        "AUTH_LOCAL_TEST_ENABLED=false",
        "AUTH_OTP_SECRET=test-only-secret-for-phone-verification"
})
@EnabledIfEnvironmentVariable(named = "TEST_DB_URL", matches = "jdbc:mysql://[^/]+/life_kit_test(?:\\?.*)?")
@ActiveProfiles("test")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class SolapiOtpIntegrationTest {
    private static final String PHONE = "01000000832";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @MockitoBean(name = "verificationClock") Clock clock;
    private static final Instant START = Instant.parse("2026-12-25T00:00:00Z");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired Gateway gateway;

    @BeforeEach
    @AfterEach
    void reset() {
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(START);
        jdbc.update("DELETE FROM phone_verifications WHERE phone_number = ?", PHONE);
        jdbc.update("DELETE c FROM user_consents c JOIN users u ON u.id=c.user_id WHERE u.phone_number=?", PHONE);
        jdbc.update("DELETE FROM users WHERE phone_number=?", PHONE);
        gateway.calls.set(0);
        gateway.code.set(null);
        gateway.reject = false;
    }

    @Test
    void signsUpAndLogsInWithSingleVerificationMessage() throws Exception {
        var challenge = requestCode();
        assertEquals(202, challenge.getStatus());
        assertEquals(1, gateway.calls.get());
        assertEquals(429, requestCode().getStatus());
        var id = JSON.readTree(challenge.getContentAsByteArray()).get("challengeId").asString();
        String code = gateway.code.getAndSet(null);
        assertNotNull(code);
        var proof = mvc.perform(post("/api/v1/auth/verifications").contentType("application/json")
                .content(JSON.writeValueAsBytes(Map.of("challengeId", id, "code", code))))
                .andReturn().getResponse();
        assertEquals(200, proof.getStatus());
        String token = JSON.readTree(proof.getContentAsByteArray()).get("proofToken").asString();
        assertFalse(token.isBlank());

        // 발송 이후 요청도 같은 회원으로 검증하며, 증표나 비밀번호는 응답 로그에 출력하지 않는다.
        String password = UUID.randomUUID().toString();
        byte[] signup = JSON.writeValueAsBytes(Map.of("name", "테스트", "password", password,
                "proofToken", token, "termsAccepted", true, "privacyAccepted", true));
        assertEquals(201, postJson("/auth/signup", signup).getStatus());
        assertEquals(400, postJson("/auth/signup", signup).getStatus());
        var login = postJson("/auth/login", JSON.writeValueAsBytes(Map.of("phone", PHONE, "password", password)));
        assertEquals(200, login.getStatus());
        var session = JSON.readTree(login.getContentAsByteArray());
        var me = mvc.perform(get("/api/v1/me")
                .header("Authorization", "Bearer " + session.get("accessToken").asString()))
                .andReturn().getResponse();
        assertEquals(200, me.getStatus());
        assertEquals("테스트", JSON.readTree(me.getContentAsByteArray()).get("name").asString());
        assertEquals(1, gateway.calls.get());
    }

    @Test
    void providerFailureDoesNotTriggerAnotherSend() throws Exception {
        gateway.reject = true;
        var response = requestCode();
        assertEquals(503, response.getStatus());
        assertTrue(response.getContentAsString().contains("SMS_UNAVAILABLE"));
        assertEquals("60", response.getHeader("Retry-After"));
        assertEquals("Retry-After", response.getHeader("Access-Control-Expose-Headers"));
        assertEquals(429, requestCode().getStatus());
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
        assertEquals("Retry-After", response.getHeader("Access-Control-Expose-Headers"));
    }

    private org.springframework.mock.web.MockHttpServletResponse postJson(String path, byte[] body) throws Exception {
        return mvc.perform(post("/api/v1" + path).contentType("application/json").content(body))
                .andReturn().getResponse();
    }

    private org.springframework.mock.web.MockHttpServletResponse requestCode() throws Exception {
        return mvc.perform(post("/api/v1/auth/challenges")
                .header("Origin", "https://life-kit-front.vercel.app").contentType("application/json")
                .content(JSON.writeValueAsBytes(Map.of("purpose", "SIGNUP", "phone", PHONE))))
                .andReturn().getResponse();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class LoopbackConfig {
        @Bean Gateway gateway() throws IOException {
            return new Gateway();
        }

        // 실제 발송 빈은 test 프로필에서 제외하고, 전송 대상만 루프백으로 고정한다.
        @Bean @Primary
        VerificationSmsSender.Live verificationSender(Gateway gateway) {
            return new SolapiConfiguration().verificationSender(gateway.client, PHONE, "");
        }
    }

    static final class Gateway implements AutoCloseable {
        final AtomicReference<String> code = new AtomicReference<>();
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
                            && PHONE.equals(first.get("to").asString()) && match.find()) {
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
