package com.lifekit.backend.expiry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.expiry.scheduler.ShareExpiryProcessor;
import com.lifekit.backend.expiry.service.ShareExpiryService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

// #21의 통합 스키마와 #73의 필터 체인을 사용한다. 업무·토큰·멱등성 저장소는 대체하지 않는다.
@SpringBootTest(properties = {
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///expiry_link",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.flyway.locations=classpath:db/migration,classpath:db/backend-b"
})
class ExpiryLinkIntegrationTest {

    private static final String ROOT = "/api/v1/guest/request";
    private static final String ACCEPT = "{\"decision\":\"ACCEPT\"}";

    @Autowired JdbcTemplate db;
    @Autowired ShareExpiryProcessor processor;
    @Autowired ShareExpiryService expiry;
    @Autowired TaskAccessTokenService tokens;

    @Test
    void deadlineOverridesCachedResultBeforeAndAfterRevocation(
            @Autowired WebApplicationContext context, @Autowired FilterChainProxy security) throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        String bearer = seedTask();
        String key = UUID.randomUUID().toString();
        mvc.perform(decision().header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(note(key).header("Authorization", bearer)).andExpect(status().isCreated());
        mvc.perform(note(key).header("Authorization", bearer)).andExpect(status().isCreated());
        assertHistory();

        // 토큰 자체는 아직 유효하다. 배치가 실행되기 전에도 업무의 기한을 우선해야 한다.
        db.update("UPDATE handover_tasks SET share_until=UTC_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE id=1");
        assertThat(revokedTokens()).isZero();
        assertEnded(mvc, bearer, key);

        processor.expireTasks(expiry.currentPolicy());
        assertThat(revokedTokens()).isOne();
        assertThat(db.queryForObject("SELECT status FROM handover_tasks WHERE id=1", String.class))
                .isEqualTo("EXPIRED");
        assertEnded(mvc, bearer, key);
    }

    private void assertEnded(MockMvc mvc, String bearer, String key) throws Exception {
        for (var request : new MockHttpServletRequestBuilder[]{
                get(ROOT), decision(), get(ROOT + "/work"), note(key), note(UUID.randomUUID().toString())}) {
            mvc.perform(request.header("Authorization", bearer))
                    .andExpect(status().isGone())
                    .andExpect(jsonPath("$.code").value("ACCESS_ENDED"));
        }
        assertHistory();
    }

    private void assertHistory() {
        assertThat(db.queryForObject("SELECT COUNT(*) FROM task_progress_logs", Integer.class)).isOne();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM idempotency_keys", Integer.class)).isOne();
    }

    private int revokedTokens() {
        return db.queryForObject("SELECT COUNT(*) FROM task_access_tokens WHERE revoked_at IS NOT NULL", Integer.class);
    }

    private MockHttpServletRequestBuilder decision() {
        return post(ROOT + "/decision").contentType("application/json").content(ACCEPT);
    }

    private MockHttpServletRequestBuilder note(String key) {
        return post(ROOT + "/records").header("Idempotency-Key", key).contentType("application/json")
                .content("{\"type\":\"NOTE\",\"note\":\"진행 기록\"}");
    }

    private String seedTask() {
        db.update("""
                INSERT INTO users(id, public_id, name, phone_number, account_type, created_at, updated_at)
                VALUES (1, 'user_a', 'owner', 'dummy-a', 'GENERAL', NOW(), NOW())
                """);
        db.update("INSERT INTO contacts(id, user_id, name, phone_number) VALUES (1, 1, 'recipient', 'dummy')");
        db.update("""
                INSERT INTO task_templates(id, public_id, user_id, contact_id, category, title)
                VALUES (1, 'tk_A', 1, 1, 'HOME', '업무')
                """);
        db.update("""
                INSERT INTO handovers(id, public_id, owner_id, initiated_by, handover_type, situation)
                VALUES (1, 'ho_A', 1, 1, 'SELF', 'OTHER')
                """);
        db.update("""
                INSERT INTO handover_recipients(id, handover_id, contact_id, recipient_name, recipient_phone_number)
                VALUES (1, 1, 1, 'recipient', 'dummy')
                """);
        var deadline = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).withNano(0);
        db.update("""
                INSERT INTO handover_tasks(id, public_id, handover_recipient_id, task_template_id, title, share_until)
                VALUES (1, 'rq_A', 1, 1, '업무', ?)
                """, deadline);
        return "Bearer " + tokens.issue(1, deadline).forDelivery();
    }
}
