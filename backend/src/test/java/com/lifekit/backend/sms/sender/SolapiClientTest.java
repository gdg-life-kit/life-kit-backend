package com.lifekit.backend.sms.sender;

import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.sms.entity.SmsMessage;
import com.lifekit.backend.sms.repository.SmsMessageRepository;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

class SolapiClientTest {

    private static final String OK = """
            {"failedMessageList":[],"groupInfo":{"groupId":"G1","status":"SENDING",
             "count":{"registeredSuccess":1,"registeredFailed":0}}}
            """;
    private static final String PHONE = "01000000000";
    private final String secret = UUID.randomUUID().toString();
    private final SmsSender.Attempt attempt = new SmsSender.Attempt(7, 1);
    private final SmsMessage message = new SmsMessage(8, PHONE, LocalDateTime.of(2026, 1, 1, 0, 0));
    private final SmsMessageRepository repository = mock(SmsMessageRepository.class);
    private final IssuedToken token = mock(IssuedToken.class);
    private final AtomicInteger calls = new AtomicInteger();
    private final ConcurrentLinkedQueue<Reply> replies = new ConcurrentLinkedQueue<>();
    private HttpServer server;
    private URI endpoint;
    private SolapiClient client;
    private SolapiSmsSender sender;
    private volatile String path;
    private volatile String method;
    private volatile String authorization;
    private volatile byte[] body;

    private record Reply(int status, String json) {}

    @Test
    void verificationUsesOneSmsAndRequiresAcceptance() {
        replies.add(new Reply(200, OK));
        var sender = new SolapiConfiguration().verificationSender(client, PHONE, "");
        String otp = String.format(java.util.Locale.ROOT, "%06d",
                java.util.concurrent.ThreadLocalRandom.current().nextInt(1000000));
        sender.sendCode(PHONE, otp);
        var messages = JsonMapper.builder().build().readTree(body).path("messages");
        assertThat(messages.size()).isEqualTo(1);
        assertThat(messages.get(0).path("type").asString()).isEqualTo("SMS");
        assertThat(messages.get(0).path("text").asString().contains(otp)).isTrue();
        assertThatThrownBy(() -> sender.sendCode("01000000001", otp)).isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> sender.sendCode(PHONE, "invalid")).isInstanceOf(AuthException.class);
        assertThat(calls.get()).isEqualTo(1);
        replies.add(new Reply(403, "{}"));
        assertThatThrownBy(() -> sender.sendCode(PHONE, otp)).isInstanceOfSatisfying(AuthException.class, ex -> {
            assertThat(ex.getStatus()).isEqualTo(503);
            assertThat(ex.getCode()).isEqualTo("SMS_UNAVAILABLE");
        });
        assertThat(calls.get()).isEqualTo(2);
    }

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::reply);
        server.start();
        endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        client = new SolapiClient(endpoint, "testKey", secret, Duration.ofSeconds(3));
        message.claim(message.getCreatedAt());
        when(repository.findOwnerName(8L)).thenReturn(Optional.of("민지"));
        when(repository.findById(7L)).thenReturn(Optional.of(message));
        when(token.forDelivery()).thenReturn(UUID.randomUUID().toString());
        sender = new SolapiSmsSender(client, repository, new TaskRequestSmsComposer("https://front.example"), PHONE, "");
    }

    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            calls.incrementAndGet();
            path = exchange.getRequestURI().toString();
            method = exchange.getRequestMethod();
            authorization = exchange.getRequestHeaders().getFirst("Authorization");
            body = exchange.getRequestBody().readAllBytes();
            Reply reply = replies.remove();
            if (reply.status() == 0) {
                try {
                    Thread.sleep(600);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            byte[] bytes = reply.json().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @AfterEach
    void close() {
        server.stop(0);
        client.close();
    }

    @Test
    void signsOneLmsAndUsesAnIndependentAttemptReference() throws Exception {
        replies.add(new Reply(200, OK));
        assertThat(sender.sendTaskRequest(attempt, 8, PHONE, token)).isEqualTo(new SmsSender.Accepted("G1"));
        assertThat(path).isEqualTo("/messages/v4/send-many/detail");
        assertThat(method).isEqualTo("POST");
        var header = Pattern.compile("HMAC-SHA256 apiKey=testKey, date=([^,]+), salt=([a-f0-9]{32}), signature=([a-f0-9]{64})")
                .matcher(authorization);
        assertThat(header.matches()).isTrue();
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        var expected = mac.doFinal((header.group(1) + header.group(2)).getBytes(StandardCharsets.UTF_8));
        assertThat(header.group(3).equals(HexFormat.of().formatHex(expected))).isTrue();
        var items = JsonMapper.builder().build().readTree(body).path("messages");
        assertThat(items.size()).isOne();
        var item = items.get(0);
        assertThat(item.path("type").asString()).isEqualTo("LMS");
        assertThat(item.path("from").asString()).isEqualTo(PHONE);
        assertThat(item.path("to").asString()).isEqualTo(PHONE);
        assertThat(item.path("text").asString().contains("민지님께서 위급상황 담당자로 지정하셨습니다.")).isTrue();
        assertThat(item.path("text").asString().endsWith("/guest/request#token=" + token.forDelivery())).isTrue();
        assertThat(item.path("customFields").path("lifeKitAttempt").asString()).isEqualTo("7-1-2026-01-01T00:00:00Z");
    }

    @ParameterizedTest
    @CsvSource({"400,PERMANENT", "401,PERMANENT", "403,PERMANENT", "429,TEMPORARY",
            "408,UNKNOWN", "500,UNKNOWN", "200,UNKNOWN", "302,UNKNOWN"})
    void classifiesWithoutBlindRetry(int status, SmsMessage.Failure expected) {
        replies.add(new Reply(status, "invalid"));
        assertThat(sender.sendTaskRequest(attempt, 8, PHONE, token)).isEqualTo(new SmsSender.Rejected(expected));
        assertThat(calls.get()).isOne();
    }

    @Test
    void registrationFailureIsNotSuccess() {
        replies.add(new Reply(200, "{\"failedMessageList\":[{\"statusCode\":\"1031\"}]}"));
        assertThat(sender.sendTaskRequest(attempt, 8, PHONE, token)).isEqualTo(new SmsSender.Rejected(PERMANENT));
    }

    @Test
    void timeoutDoesNotResend() {
        replies.add(new Reply(0, ""));
        try (var slow = new SolapiClient(endpoint, "testKey", secret, Duration.ofMillis(200))) {
            assertThat(slow.send(attempt, message, PHONE, "test")).isEqualTo(new SmsSender.Rejected(UNKNOWN));
        }
        assertThat(calls.get()).isOne();
    }

    @Test
    void matchesOnlyExactAttemptOnLaterPageWithoutSending() {
        replies.add(new Reply(200, """
                {"nextKey":"next","messageList":{"M1":{"groupId":"G2","type":"LMS","to":"01000000000",
                "statusCode":"4000","customFields":{"lifeKitAttempt":"7-2-2026-01-01T00:00:00Z"}}}}
                """));
        replies.add(new Reply(200, """
                {"messageList":{"M2":{"groupId":"G1","type":"LMS","to":"01000000000",
                "statusCode":"3000","customFields":{"lifeKitAttempt":"7-1-2026-01-01T00:00:00Z"}}}}
                """));
        assertThat(client.lookup(attempt, message)).isEqualTo(new SmsSender.Accepted("G1"));
        assertThat(method).isEqualTo("GET");
        assertThat(path).startsWith("/messages/v4/list?").endsWith("startKey=next").doesNotContain(PHONE);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void emptyOrUnavailableLookupIsNotProofOfRejection() {
        replies.add(new Reply(200, "{\"messageList\":{}}"));
        replies.add(new Reply(403, "{}"));
        for (int i = 0; i < 2; i++) {
            assertThat(client.lookup(attempt, message)).isEqualTo(new SmsSender.Rejected(UNKNOWN));
        }
    }

    @Test
    void refusesOtherRecipientsAndStaleClaimsBeforeNetwork() {
        assertThat(sender.sendTaskRequest(attempt, 8, "01000000001", token)).isEqualTo(new SmsSender.Rejected(PERMANENT));
        assertThat(sender.sendTaskRequest(new SmsSender.Attempt(7, 2), 8, PHONE, token))
                .isEqualTo(new SmsSender.Rejected(UNKNOWN));
        verifyNoInteractions(token);
        assertThat(calls.get()).isZero();
    }

    @Test
    void manualRunRequiresExactConfirmation() throws IOException {
        for (String input : new String[]{"", "\n", "send 1\n", "NO\nSEND 1\n"}) {
            assertThat(manual(input)).contains("취소");
        }
        assertThat(calls.get()).isZero();
    }

    @Test
    void manualRunSendsOnePlainLmsToSenderOnly() throws IOException {
        replies.add(new Reply(200, OK));
        assertThat(manual("SEND 1\nSEND 1\n")).contains("접수 성공").doesNotContain(PHONE, secret);
        assertThat(calls.get()).isOne();
        var items = JsonMapper.builder().build().readTree(body).path("messages");
        assertThat(items.size()).isOne();
        var item = items.get(0);
        assertThat(item.path("from").asString()).isEqualTo(PHONE);
        assertThat(item.path("to").asString()).isEqualTo(PHONE);
        assertThat(item.path("type").asString()).isEqualTo("LMS");
        assertThat(item.path("text").asString()).contains("테스트").doesNotContain("http", "token", PHONE);
        assertThat(item.path("customFields").path("lifeKitAttempt").asString()).startsWith("0-1-");
    }

    @ParameterizedTest
    @CsvSource({"429,요청 제한", "500,미확정", "403,접수 거절"})
    void manualRunNeverRetries(int status, String expected) throws IOException {
        replies.add(new Reply(status, "invalid"));
        assertThat(manual("SEND 1\n")).contains(expected).doesNotContain(PHONE, secret);
        assertThat(calls.get()).isOne();
    }

    private String manual(String input) throws IOException {
        return SolapiManualSend.run(client, PHONE, new BufferedReader(new StringReader(input)));
    }
}
