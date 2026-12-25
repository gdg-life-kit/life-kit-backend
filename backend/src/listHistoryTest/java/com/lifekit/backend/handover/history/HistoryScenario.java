package com.lifekit.backend.handover.history;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.auth.service.JwtTokenService;
import com.lifekit.backend.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
"spring.datasource.url=jdbc:tc:mysql:8.4:///history",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.flyway.locations=classpath:db/migration"
})
abstract class HistoryScenario {

    @Autowired JdbcTemplate db;
    @Autowired JwtTokenService jwt;
    @Autowired UserRepository users;

    private String issueMember(String publicId) {
        return jwt.issue(users.findByPublicId(publicId).orElseThrow()).getTokenValue();
    }

    private MockMvc mvc;
    private long id;
    String owner;
    String delegate;

    @BeforeEach
    void setup(@Autowired WebApplicationContext context, @Autowired FilterChainProxy chain) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(chain).build();
    }

    void prepare(long id) {
        this.id = id;
        db.update("""
                INSERT INTO users(id, public_id, name, phone_number, account_type, created_at, updated_at)
                VALUES (?, ?, 'owner', ?, 'GENERAL', NOW(), NOW()),
                       (?, ?, 'delegate', ?, 'DELEGATE_ONLY', NOW(), NOW())
                """, id, "user_" + id, "dummy-" + id, id + 100, "delegate_" + id, "delegate-" + id);
        connect(id);
        db.update("""
                INSERT INTO handovers(id, public_id, owner_id, initiated_by, delegation_id, handover_type, situation, started_at)
                VALUES (?, ?, ?, ?, ?, 'DELEGATE', 'EMERGENCY', UTC_TIMESTAMP(6))
                """, id, "ho_" + id, id, id + 100, id);
        // 해제 전후 동일 JWT로 요청해 권한 판단이 현재 연결 상태를 따르는지 확인한다.
        owner = issueMember("user_" + id);
        delegate = issueMember("delegate_" + id);
    }

    private void connect(long connection) {
        db.update("""
                INSERT INTO delegations(id, public_id, owner_id, delegate_id, delegate_name, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'delegate', 'ACTIVE', NOW(), NOW())
                """, connection, "dg_" + connection, id, id + 100);
    }

    void reconnect() {
        connect(id + 200);
    }

    void revoke(boolean byOwner) throws Exception {
        mvc.perform(delete("/api/v1/delegations/{id}", "dg_" + id)
                        .header("Authorization", "Bearer " + (byOwner ? owner : delegate)))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    ResultActions query(String path, String token) throws Exception {
        return mvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(header().string("Cache-Control", "no-store"));
    }
}
