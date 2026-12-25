package com.lifekit.backend.accesslog.web;

import static org.springframework.http.HttpHeaders.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.flyway.locations=classpath:db/migration",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///access_history",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.datasource.username=test", "spring.datasource.password=test",
        "spring.jpa.hibernate.ddl-auto=none", "spring.flyway.enabled=true"
})
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS,
        scripts = {"/history/references.sql", "/history/create_access_logs.sql"},
        statements = {
                "ALTER TABLE handovers ADD public_id VARCHAR(64)",
                "ALTER TABLE handover_recipients ADD recipient_name VARCHAR(64)",
                "ALTER TABLE handover_tasks ADD public_id VARCHAR(64), ADD title VARCHAR(100)"
        })
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("local")
@Transactional
class AccessHistoryBrowserTest {
    private static final String PATH = "/api/v1/me/access-logs";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;

    @Test
    void browserCanPageUntilLogoutButCannotReuseTheRevokedSession() throws Exception {
        var owner = login("01000000444");
        var delegate = login("01000000445");
        seed(owner.id(), delegate.id());

        for (String origin : List.of("https://life-kit-front.vercel.app", "http://localhost:5173")) {
            mvc.perform(options(PATH).header(ORIGIN, origin)
                            .header(ACCESS_CONTROL_REQUEST_METHOD, "GET")
                            .header(ACCESS_CONTROL_REQUEST_HEADERS, "authorization"))
                    .andExpect(status().isOk())
                    .andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, origin));

            // 마지막 페이지 다음을 요청해도 이전 기록이나 다른 회원의 기록을 반환하지 않는다.
            mvc.perform(get(PATH).header(ORIGIN, origin).header(AUTHORIZATION, owner.bearer())
                            .param("page", "2").param("size", "1"))
                    .andExpect(status().isOk())
                    .andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, origin))
                    .andExpect(header().string(CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.items").isEmpty())
                    .andExpect(jsonPath("$.hasNext").value(false));
        }

        mvc.perform(delete("/api/v1/auth/session").header(AUTHORIZATION, owner.bearer()))
                .andExpect(status().isNoContent());
        mvc.perform(get(PATH).header(ORIGIN, "https://life-kit-front.vercel.app")
                        .header(AUTHORIZATION, owner.bearer()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(ACCESS_CONTROL_ALLOW_ORIGIN, "https://life-kit-front.vercel.app"))
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"))
                .andExpect(jsonPath("$.items").doesNotExist());
    }

    @Test
    void requiresMemberAndValidPage() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        String opaque = Base64.getUrlEncoder().withoutPadding().encodeToString(new SecureRandom().generateSeed(32));
        mvc.perform(get(PATH).header(AUTHORIZATION, "Bearer " + opaque)).andExpect(status().isUnauthorized());
        var owner = login("01000000443");
        for (String query : List.of("size=0", "size=51", "page=-1", "size=abc", "page=2147483648")) {
            mvc.perform(get(PATH + "?" + query).header(AUTHORIZATION, owner.bearer()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
    }

    private void seed(long owner, long delegate) {
        jdbc.update("INSERT INTO delegations VALUES(1,?,?,'ACTIVE')", owner, delegate);
        jdbc.update("INSERT INTO handovers VALUES(1,'ACTIVE',?,?,1,'ho_history')", owner, delegate);
        jdbc.update("INSERT INTO handover_recipients VALUES(1,1,'지정 담당자')");
        jdbc.update("INSERT INTO handover_tasks VALUES(1,1,'ACCEPTED','2026-12-26',NULL,'req_history','화분 관리')");
        jdbc.update("INSERT INTO task_access_tokens VALUES(1,1,'2026-12-26',NULL)");
        // 같은 시각이면 나중에 기록된 요청이 먼저 나온다. 다른 종류의 이벤트는 노출하지 않는다.
        jdbc.update("""
                INSERT INTO access_logs(handover_task_id,access_token_id,action,success,accessed_at)
                VALUES(1,1,'READ_SHARED_INFO',TRUE,'2026-12-24 16:00:00'),
                      (1,1,'READ_SHARED_INFO',FALSE,'2026-12-24 16:00:00'),
                      (1,1,'OTHER',TRUE,'2026-12-25 16:00:00')
                """);
    }

    private Member login(String phone) throws Exception {
        String password = UUID.randomUUID() + "Aa1!";
        var user = users.saveAndFlush(new User("열람 테스트", phone, encoder.encode(password),
                AccountType.GENERAL, LocalDateTime.now(ZoneOffset.UTC)));
        String response = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"%s","password":"%s"}
                                """.formatted(phone, password)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.member.userId").value(user.getPublicId()))
                .andReturn().getResponse().getContentAsString();
        return new Member(user.getId(), "Bearer " + JsonPath.<String>read(response, "$.accessToken"));
    }

    private record Member(Long id, String bearer) {
        @Override public String toString() { return "Member[redacted]"; }
    }
}
