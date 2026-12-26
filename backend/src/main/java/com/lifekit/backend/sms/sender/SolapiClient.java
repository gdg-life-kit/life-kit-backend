package com.lifekit.backend.sms.sender;

import static com.lifekit.backend.sms.entity.SmsMessage.Failure.*;

import com.lifekit.backend.sms.entity.SmsMessage;
import com.lifekit.backend.sms.sender.SmsSender.Accepted;
import com.lifekit.backend.sms.sender.SmsSender.Attempt;
import com.lifekit.backend.sms.sender.SmsSender.Rejected;
import com.lifekit.backend.sms.sender.SmsSender.Result;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class SolapiClient implements AutoCloseable {

    private static final String FIELD = "lifeKitAttempt";
    private static final String BASE = "/messages/v4/";
    private final JsonMapper json = JsonMapper.builder().build();
    private final SecureRandom random = new SecureRandom();
    private final HttpClient http;
    private final URI endpoint;
    private final String key;
    private final SecretKeySpec secret;
    private final Duration timeout;

    SolapiClient(URI endpoint, String key, String secret, Duration timeout) {
        if (key.isBlank() || secret.isBlank() || !key.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("SOLAPI 인증 설정을 확인하세요.");
        }
        this.endpoint = endpoint;
        this.key = key;
        this.secret = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        this.timeout = timeout;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    Result send(Attempt attempt, SmsMessage message, String from, String text) {
        // 한 그룹에 업무 한 건만 접수한다. 문자 링크를 자르거나 단문으로 변환하지 않는다.
        var item = Map.of("from", from, "to", message.getRecipientPhoneNumber(), "type", "LMS",
                "subject", "Life Kit", "text", text, "customFields", Map.of(FIELD, reference(attempt, message)));
        return submit(item);
    }

    boolean sendVerification(String from, String phone, String code) {
        return submit(Map.of("from", from, "to", phone, "type", "SMS",
                "text", "[Life Kit] 인증번호 " + code + " (3분 이내 입력)")) instanceof Accepted;
    }

    private Result submit(Map<String, ?> item) {
        try {
            var request = request("send-many/detail").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(Map.of("messages", List.of(item)))))
                    .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            int status = response.statusCode();
            if (status == 429) {
                return new Rejected(TEMPORARY);
            }
            if (status == 400 || status == 401 || status == 403 || status == 404 || status == 413 || status == 422) {
                return new Rejected(PERMANENT);
            }
            if (status < 200 || status >= 300) {
                return new Rejected(UNKNOWN);
            }
            var root = json.readTree(response.body());
            var group = root.path("groupInfo");
            var failures = root.path("failedMessageList");
            if (failures.isArray() && failures.size() == 1) {
                return new Rejected(PERMANENT);
            }
            // 등록 성공은 공급자 접수 기준이다. 단말기 수신 성공으로 해석하지 않는다.
            if (failures.isArray() && failures.isEmpty()
                    && group.path("count").path("registeredSuccess").asInt(-1) == 1
                    && group.path("count").path("registeredFailed").asInt(-1) == 0
                    && acceptedStatus(group)) {
                return accepted(group);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ignored) {
            // 원문과 예외에 포함될 수 있는 키·연락처·토큰을 로그로 남기지 않는다.
        }
        return new Rejected(UNKNOWN);
    }

    Result lookup(Attempt attempt, SmsMessage message) {
        if (message.getLastAttemptAt() == null || message.getRetryCount() + 1 != attempt.number()) {
            return new Rejected(UNKNOWN);
        }
        var time = message.getLastAttemptAt().toInstant(ZoneOffset.UTC);
        String ref = reference(attempt, message);
        // customFields 직접 검색은 지원하지 않는다. 발송 시각 주위의 제한된 범위만 조회한다.
        String query = "list?type=LMS&limit=100&startDate=" + time.minusSeconds(300)
                + "&endDate=" + time.plusSeconds(300);
        String cursor = "";
        try {
            for (int page = 0; page < 5; page++) {
                var response = http.send(request(query + cursor).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() != 200) {
                    break;
                }
                var root = json.readTree(response.body());
                for (JsonNode row : root.path("messageList")) {
                    if (ref.equals(row.path("customFields").path(FIELD).asString(""))
                            && message.getRecipientPhoneNumber().equals(row.path("to").asString(""))
                            && "LMS".equals(row.path("type").asString(""))) {
                        return switch (row.path("statusCode").asString("")) {
                            case "3000", "4000" -> accepted(row);
                            default -> new Rejected(UNKNOWN);
                        };
                    }
                }
                String next = root.path("nextKey").asString("");
                if (next.isBlank()) {
                    break;
                }
                cursor = "&startKey=" + URLEncoder.encode(next, StandardCharsets.UTF_8);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ignored) {
            // 조회 오류나 검색 지연은 미접수 근거가 아니다. 재발송하지 않고 다음 조회를 기다린다.
        }
        return new Rejected(UNKNOWN);
    }

    private boolean acceptedStatus(JsonNode group) {
        String status = group.path("status").asString("");
        return "SENDING".equals(status) || "COMPLETE".equals(status);
    }

    private Result accepted(JsonNode node) {
        String id = node.path("groupId").asString("");
        return id.matches("[A-Za-z0-9_-]{1,100}") ? new Accepted(id) : new Rejected(UNKNOWN);
    }

    // DB 재생성으로 같은 숫자 ID가 반복돼도 선점 시각이 다른 시도를 혼동하지 않는다.
    private String reference(Attempt attempt, SmsMessage message) {
        return attempt.providerKey() + "-" + message.getLastAttemptAt().toInstant(ZoneOffset.UTC);
    }

    private HttpRequest.Builder request(String path) {
        String date = Instant.ofEpochMilli(System.currentTimeMillis()).toString();
        byte[] nonce = new byte[16];
        random.nextBytes(nonce);
        String salt = HexFormat.of().formatHex(nonce);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(secret);
            String signature = HexFormat.of().formatHex(mac.doFinal((date + salt).getBytes(StandardCharsets.UTF_8)));
            return HttpRequest.newBuilder(endpoint.resolve(BASE + path)).timeout(timeout)
                    .header("Authorization", "HMAC-SHA256 apiKey=" + key + ", date=" + date
                            + ", salt=" + salt + ", signature=" + signature);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SOLAPI 요청 인증을 준비하지 못했습니다.");
        }
    }

    @Override
    public void close() {
        http.close();
    }
}
