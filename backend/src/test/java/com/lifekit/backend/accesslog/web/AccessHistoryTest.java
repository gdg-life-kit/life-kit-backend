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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.flyway.locations=classpath:db/migration",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///access_history",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("local")
@Transactional
class AccessHistoryTest {
    private static final String PATH = "/api/v1/me/access-logs";
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;

    @Test
    void ownerRetainsHistoryAfterEndButInitiatorCannotReadIt() throws Exception {
        var owner = login("01000000441");
        var delegate = login("01000000442");
        seed(owner.id(), delegate.id());
        mvc.perform(get(PATH).header(AUTHORIZATION, owner.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2));
        mvc.perform(get(PATH).header(AUTHORIZATION, delegate.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());

        // 진행 중에는 인계 현황을 볼 수 있는 대리인도 본인의 열람 기록은 볼 수 없다.
        jdbc.update("UPDATE delegations SET status='REVOKED' WHERE id=1");
        jdbc.update("UPDATE handovers SET status='ENDED', ended_at=UTC_TIMESTAMP() WHERE id=1");
        jdbc.update("UPDATE handover_tasks SET status='REVOKED' WHERE id=1");
        jdbc.update("UPDATE task_access_tokens SET revoked_at=UTC_TIMESTAMP() WHERE id=1");
        mvc.perform(get(PATH).header(AUTHORIZATION, delegate.bearer()).param("userId", owner.publicId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get(PATH).header(AUTHORIZATION, owner.bearer()).param("size", "1"))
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
        mvc.perform(get(PATH).header(AUTHORIZATION, owner.bearer()).param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].success").value(true))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get(PATH).header(AUTHORIZATION, owner.bearer()))
                .andExpect(jsonPath("$.items.length()").value(2));
    }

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
        jdbc.update("INSERT INTO contacts(id,user_id,name,phone_number) VALUES(1,?,'변경된 이름','01000000000')", owner);
        jdbc.update("""
                INSERT INTO task_templates(id,public_id,user_id,contact_id,category,title)
                VALUES(1,'tk_history',?,1,'HOME','수정 후 제목')
                """, owner);
        jdbc.update("""
                INSERT INTO delegations(id,public_id,owner_id,delegate_id,status,delegate_name,created_at,updated_at)
                VALUES(1,'dl_history',?,?,'ACTIVE','대리인',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, owner, delegate);
        jdbc.update("""
                INSERT INTO handovers(id,public_id,owner_id,initiated_by,delegation_id,handover_type,situation,status,ended_at)
                VALUES(1,'ho_history',?,?,1,'EMERGENCY','OTHER','ACTIVE',NULL)
                """, owner, delegate);
        jdbc.update("""
                INSERT INTO handover_recipients(id,handover_id,contact_id,recipient_name,recipient_phone_number)
                VALUES(1,1,1,'지정 담당자','01000000000')
                """);
        jdbc.update("""
                INSERT INTO handover_tasks(id,public_id,handover_recipient_id,task_template_id,title,share_until,status)
                VALUES(1,'req_history',1,1,'화분 관리','2026-12-26','ACCEPTED')
                """);
        jdbc.update("""
                INSERT INTO task_access_tokens(id,handover_task_id,token_hash,created_at,expires_at,revoked_at)
                VALUES(1,1,SHA2(UUID(),256),'2026-12-20','2026-12-26',NULL)
                """);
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
        return new Member(user.getId(), user.getPublicId(), "Bearer " + JsonPath.<String>read(response, "$.accessToken"));
    }

    private record Member(Long id, String publicId, String bearer) {
        @Override public String toString() { return "Member[redacted]"; }
    }
}
