package com.lifekit.backend.security;

import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

// 실제 로그인과 별개 요청의 커밋 결과를 검증하기 위해 테스트 전체를 트랜잭션으로 감싸지 않는다.
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///session_boundary",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
abstract class SessionBoundaryFixture {

    static final String API = "/api/v1";
    static final String LINK = API + "/guest/request";
    static final String LIST = API + "/handovers";
    private static final AtomicLong IDS = new AtomicLong();

    @Autowired JdbcTemplate db;
    @Autowired TaskAccessTokenService tokens;
    @Autowired PasswordEncoder encoder;
    @Autowired JsonMapper json;

    MockMvc mvc;
    final long id = IDS.incrementAndGet();
    private final String phone = "010%08d".formatted(id);
    private final String password = UUID.randomUUID().toString();
    String member;
    String link;

    @BeforeEach
    void prepare(@Autowired WebApplicationContext context, @Autowired FilterChainProxy security) throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        db.update("""
                INSERT INTO users(id, public_id, name, phone_number, password_hash, account_type, created_at, updated_at)
                VALUES (?, ?, 'owner', ?, ?, 'GENERAL', NOW(), NOW())
                """, id, "user_" + id, phone, encoder.encode(password));
        db.update("INSERT INTO contacts(id, user_id, name, phone_number) VALUES (?, ?, 'recipient', 'dummy')", id, id);
        db.update("""
                INSERT INTO task_templates(id, public_id, user_id, contact_id, category, title)
                VALUES (?, ?, ?, ?, 'HOME', '업무')
                """, id, "tk_" + id, id, id);
        db.update("""
                INSERT INTO handovers(id, public_id, owner_id, initiated_by, handover_type, situation, started_at)
                VALUES (?, ?, ?, ?, 'SELF', 'EMERGENCY', UTC_TIMESTAMP(6))
                """, id, "ho_" + id, id, id);
        db.update("""
                INSERT INTO handover_recipients(id, handover_id, contact_id, recipient_name, recipient_phone_number)
                VALUES (?, ?, ?, 'recipient', 'dummy')
                """, id, id, id);
        member = login();
        link = issue(id);
    }

    String login() throws Exception {
        var response = mvc.perform(post(API + "/auth/login").contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("phone", phone, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse();
        return "Bearer " + json.readTree(response.getContentAsByteArray()).get("accessToken").asString();
    }

    String issue(long task) {
        var deadline = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);
        db.update("""
                INSERT INTO handover_tasks(id, public_id, handover_recipient_id, task_template_id, title, share_until)
                VALUES (?, ?, ?, ?, '업무', ?)
                """, task, "rq_" + task, id, task, deadline);
        return "Bearer " + tokens.issue(task, deadline).forDelivery();
    }

    MockHttpServletRequestBuilder decision() {
        return post(LINK + "/decision").contentType("application/json").content("{\"decision\":\"ACCEPT\"}");
    }
}
