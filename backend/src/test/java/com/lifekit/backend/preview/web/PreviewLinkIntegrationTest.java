package com.lifekit.backend.preview.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.auth.service.JwtTokenService;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///preview_link",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "lifekit.rate-limit.limits.link-01=2",
        "lifekit.rate-limit.limits.invalid-link=2"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/link/participants.sql")
class PreviewLinkIntegrationTest {
    private static final String PATH = "/api/v1/guest/request";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired TaskAccessTokenService tokens;
    @Autowired JwtTokenService jwt;

    private String first;
    private String second;

    @BeforeEach
    void issueLinks() {
        jdbc.update("DELETE FROM notifications");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("DELETE FROM handover_tasks");
        jdbc.update("UPDATE handovers SET status='ACTIVE'");
        var until = LocalDateTime.now(ZoneOffset.UTC).plusDays(1).truncatedTo(ChronoUnit.MICROS);
        jdbc.update("""
                INSERT INTO handover_tasks(id, public_id, handover_recipient_id, task_template_id, title, share_until)
                VALUES (1,'rq_a',1,1,'first',?), (2,'rq_b',1,2,'second',?)
                """, until, until);
        first = "Bearer " + tokens.issue(1, until).forDelivery();
        second = "Bearer " + tokens.issue(2, until).forDelivery();
    }

    @Test
    void decisionsAreIsolatedAndRejectionNotifiesOnce() throws Exception {
        // 재전송된 거절은 같은 업무의 알림을 중복 생성하지 않는다.
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(PATH + "/decision").header("Authorization", first)
                            .contentType("application/json").content("{\"decision\":\"REJECT\"}"))
                    .andExpect(status().isOk());
        }
        mvc.perform(post(PATH + "/decision").header("Authorization", second)
                        .contentType("application/json").content("{\"decision\":\"ACCEPT\"}"))
                .andExpect(status().isOk());
        mvc.perform(get(PATH).header("Authorization", first))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
        mvc.perform(get(PATH).header("Authorization", second))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACCEPTED"));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM notifications WHERE notification_type='TASK_REJECTED'
                  AND user_id=11 AND task_template_id=1
                """, Integer.class)).isOne();
    }

    @Test
    void scopesPreviewAndQuotaToTheVerifiedLink() throws Exception {
        mvc.perform(get(PATH).header("Authorization", "Bearer " + jwt.issue("u_owner").getTokenValue()))
                .andExpect(status().isUnauthorized());
        // 필터와 서비스가 동일 요청을 중복 차감하면 두 번째 조회부터 실패한다.
        for (int i = 0; i < 2; i++) {
            mvc.perform(get(PATH).header("Authorization", first).param("requestId", "rq_b"))
                    .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.requestId").value("rq_a"))
                    .andExpect(jsonPath("$.sharedInfo").doesNotExist());
        }
        mvc.perform(get(PATH).header("Authorization", first))
                .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
        mvc.perform(get(PATH).header("Authorization", second))
                .andExpect(status().isOk()).andExpect(jsonPath("$.requestId").value("rq_b"));
        jdbc.update("UPDATE handovers SET status='ENDED'");
        mvc.perform(get(PATH).header("Authorization", second))
                .andExpect(status().isGone()).andExpect(jsonPath("$.code").value("ACCESS_ENDED"));
    }
}
