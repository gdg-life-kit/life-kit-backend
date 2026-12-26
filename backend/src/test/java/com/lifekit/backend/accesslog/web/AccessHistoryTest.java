package com.lifekit.backend.accesslog.web;

import static org.springframework.http.HttpHeaders.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "spring.flyway.locations=classpath:db/migration",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///access_history",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.datasource.username=test", "spring.datasource.password=test",
        "spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.enabled=true"
})
@Transactional
class AccessHistoryTest {
    private static final String PATH = "/api/v1/me/access-logs";
    private MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;

    // 인증 주체의 경계값은 직접 주입하고 실제 필터는 AccessHistoryBrowserTest에서 검증한다.
    @BeforeEach
    void setup(WebApplicationContext context) {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void ownerRetainsHistoryAfterEndButInitiatorCannotReadIt() throws Exception {
        var owner = member("01000000441");
        var delegate = member("01000000442");
        AccessHistoryFixture.seed(jdbc, owner.id(), delegate.id());
        mvc.perform(get(PATH).principal(owner.authentication()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2));
        mvc.perform(get(PATH).principal(delegate.authentication()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());

        // 진행 중에는 인계 현황을 볼 수 있는 대리인도 본인의 열람 기록은 볼 수 없다.
        jdbc.update("UPDATE delegations SET status='REVOKED' WHERE id=1");
        jdbc.update("UPDATE handovers SET status='ENDED' WHERE id=1");
        jdbc.update("UPDATE handover_tasks SET status='REVOKED' WHERE id=1");
        jdbc.update("UPDATE task_access_tokens SET revoked_at=UTC_TIMESTAMP() WHERE id=1");
        mvc.perform(get(PATH).principal(delegate.authentication()).param("userId", owner.publicId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get(PATH).principal(owner.authentication()).param("size", "1"))
                .andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].length()").value(6))
                .andExpect(jsonPath("$.items[0].handoverId").value("ho_history"))
                .andExpect(jsonPath("$.items[0].requestId").value("req_history"))
                .andExpect(jsonPath("$.items[0].assigneeName").value("지정 담당자"))
                .andExpect(jsonPath("$.items[0].title").value("화분 관리"))
                .andExpect(jsonPath("$.items[0].accessedAt").value("2026-12-25T01:00:00+09:00"))
                .andExpect(jsonPath("$.items[0].success").value(false))
                .andExpect(jsonPath("$.hasNext").value(true));
        mvc.perform(get(PATH).principal(owner.authentication()).param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].success").value(true))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get(PATH).principal(owner.authentication()))
                .andExpect(jsonPath("$.items.length()").value(2));
    }

    @Test
    void pageAfterLastContainsNoRecordsAndIsNotCached() throws Exception {
        var owner = member("01000000444");
        var delegate = member("01000000445");
        AccessHistoryFixture.seed(jdbc, owner.id(), delegate.id());
        mvc.perform(get(PATH).principal(owner.authentication()).param("page", "2").param("size", "1"))
                .andExpect(status().isOk()).andExpect(header().string(CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.items").isEmpty()).andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    void requiresMemberAndValidPage() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        var owner = member("01000000443");
        mvc.perform(get(PATH).principal(principal(owner.publicId(), "task-link")))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(PATH).principal(principal("unknown", "life-kit-member")))
                .andExpect(status().isUnauthorized());
        for (String query : List.of("size=0", "size=51", "page=-1", "size=abc", "page=2147483648")) {
            mvc.perform(get(PATH + "?" + query).principal(owner.authentication()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
    }

    private Member member(String phone) {
        var user = users.saveAndFlush(new User("열람 테스트", phone, UUID.randomUUID().toString(),
                AccountType.GENERAL, LocalDateTime.now(ZoneOffset.UTC)));
        return new Member(user.getId(), user.getPublicId(), principal(user.getPublicId(), "life-kit-member"));
    }

    private Authentication principal(String subject, String audience) {
        var jwt = Jwt.withTokenValue(UUID.randomUUID().toString()).header("typ", "JWT")
                .subject(subject).audience(List.of(audience)).build();
        return UsernamePasswordAuthenticationToken.authenticated(jwt, null, List.of());
    }

    private record Member(Long id, String publicId, Authentication authentication) {}
}
