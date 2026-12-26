package com.lifekit.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.lifekit.backend.auth.service.VerificationSmsSender;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// 업무 등록부터 인계 예약까지 전체 행 수를 검증하므로 다른 테스트와 DB를 공유하지 않는다.
@SpringBootTest(properties = {"LIFE_KIT_TERMS_VERSION=test", "LIFE_KIT_PRIVACY_VERSION=test",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///delegation_task_flow",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "AUTH_OTP_SECRET=isolated-delegation-flow-test-only",
        "lifekit.sms.enabled=false", "lifekit.sms.confirmation-enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.test.mockmvc.print=NONE"})
@ActiveProfiles("local")
@AutoConfigureMockMvc
class DelegationHandoverFlowTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean VerificationSmsSender sender;

    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<String, String> codes = new HashMap<>();

    private JsonNode call(String path, String jwt, Object data, int expected) throws Exception {
        var request = data == null ? get("/api/v1" + path) : post("/api/v1" + path);
        if (data != null) request.contentType("application/json").content(json.writeValueAsBytes(data));
        if (jwt != null) request.header("Authorization", "Bearer " + jwt);
        if (path.endsWith("/handovers")) request.header("Idempotency-Key", UUID.randomUUID().toString());
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(expected, response.getStatus(), path);
        return json.readTree(response.getContentAsByteArray());
    }

    private String proof(String phone, String jwt, String id) throws Exception {
        var body = id == null ? Map.of("purpose", "SIGNUP", "phone", phone)
                : Map.of("purpose", "DELEGATION_CONFIRM", "phone", phone, "delegationId", id);
        String challenge = call("/auth/challenges", jwt, body, 202).get("challengeId").asString();
        return call("/auth/verifications", jwt,
                Map.of("challengeId", challenge, "code", codes.remove(phone)), 200).get("proofToken").asString();
    }

    private String member(String phone) throws Exception {
        String password = "Test1!" + UUID.randomUUID();
        call("/auth/signup", null, Map.of("name", "테스트", "password", password,
                "proofToken", proof(phone, null, null), "termsAccepted", true, "privacyAccepted", true), 201);
        return call("/auth/login", null, Map.of("phone", phone, "password", password), 200)
                .get("accessToken").asString();
    }

    private int accepted() {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM notifications WHERE notification_type = 'DELEGATION_ACCEPTED'
                """, Integer.class);
    }

    @Test
    void confirmationUnlocksTasksAndStartExactlyOnce() throws Exception {
        doAnswer(inv -> {
            codes.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(sender).sendCode(anyString(), anyString());
        String owner = member("01000000871");
        String phone = "01000000872";
        String other = member(phone);
        String id = call("/delegations", owner, Map.of("name", "대리인", "phone", phone,
                "relationship", "FAMILY"), 201).get("delegationId").asString();
        String d = "/delegations/" + id;
        assertEquals("PENDING_VERIFICATION", call(d + "/decision", other, Map.of("decision", "ACCEPT"), 200)
                .get("status").asString());
        assertEquals(0, accepted());
        call(d + "/tasks", other, null, 403);
        assertEquals("TASK_NOT_ALLOWED", call(d + "/handovers", other, Map.of(
                "settingsVersion", 1, "taskIds", List.of("tk_31")), 403).get("code").asString());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM handovers", Integer.class).intValue());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM sms_messages", Integer.class).intValue());

        var body = Map.of("proofToken", proof(phone, other, id));
        assertEquals("ACTIVE", call(d + "/verify", other, body, 200).get("status").asString());
        assertEquals("DELEGATION_NOT_VERIFYING", call(d + "/verify", other, body, 409).get("code").asString());
        assertEquals(1, accepted());

        String entry = call("/me/life-entries", owner, Map.of("category", "PET", "label", "위치",
                "value", "서랍"), 201).get("entryId").asString();
        String task = call("/me/tasks", owner, Map.of("category", "PET", "title", "사료 주기",
                "assigneeName", "담당자", "assigneePhone", "01000000873", "sharedEntryIds", List.of(entry),
                "allowDelegate", true, "shareEndDate",
                java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(3).toString()), 201)
                .get("taskId").asString();
        var allowed = call(d + "/tasks", other, null, 200);
        assertEquals(task, allowed.get("items").get(0).get("taskId").asString());
        call(d + "/handovers", other, Map.of("settingsVersion", allowed.get("settingsVersion").asLong(),
                "taskIds", List.of(task)), 201);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM handovers", Integer.class).intValue());
    }
}
