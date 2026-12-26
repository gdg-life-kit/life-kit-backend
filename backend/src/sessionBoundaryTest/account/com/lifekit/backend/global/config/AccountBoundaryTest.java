package com.lifekit.backend.global.config;

import static org.springframework.http.HttpHeaders.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

// 요청마다 별도 트랜잭션으로 회원 변경을 커밋한 뒤 다음 요청에서 JWT를 재검증한다.
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///account_boundary",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate"
})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("local")
@Import(LoginJwtSecurityTest.MemberProbe.class)
class AccountBoundaryTest {
    private static final String PHONE = "01000000734";
    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;

    @Test
    void accountChangesRevokeEverySessionWhileLogoutOnlyRevokesOne() throws Exception {
        String current = UUID.randomUUID() + "Aa1!";
        String next = UUID.randomUUID() + "Aa1!";
        users.saveAndFlush(new User("인증 테스트", PHONE, encoder.encode(current),
                AccountType.GENERAL, LocalDateTime.now(ZoneOffset.UTC)));
        String first = login(current);
        String second = login(current);
        allowed(first);
        allowed(second);

        mvc.perform(put("/api/v1/me/password").header(AUTHORIZATION, first)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword":"%s","newPassword":"%s"}
                                """.formatted(current, next)))
                .andExpect(status().isNoContent());
        rejected(first);
        rejected(second);

        String third = login(next);
        String fourth = login(next);
        mvc.perform(delete("/api/v1/auth/session").header(AUTHORIZATION, third))
                .andExpect(status().isNoContent());
        rejected(third);
        allowed(fourth);

        mvc.perform(delete("/api/v1/me").header(AUTHORIZATION, fourth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword":"%s"}
                                """.formatted(next)))
                .andExpect(status().isNoContent());
        rejected(fourth);
    }

    private String login(String password) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"%s","password":"%s"}
                                """.formatted(PHONE, password)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonPath.<String>read(body, "$.accessToken");
    }

    private static final List<String> ROUTES = List.of("/api/v1/me", "/api/v1/handovers",
            "/api/v1/me/notifications", "/api/v1/me/access-logs");

    private void allowed(String bearer) throws Exception {
        for (String path : ROUTES) {
            mvc.perform(get(path).param("securityProbe", "").header(AUTHORIZATION, bearer))
                    .andExpect(status().isOk());
        }
    }

    private void rejected(String bearer) throws Exception {
        for (String path : ROUTES) {
            mvc.perform(get(path).param("securityProbe", "").header(AUTHORIZATION, bearer))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"))
                    .andExpect(header().string(WWW_AUTHENTICATE, "Bearer"))
                    .andExpect(header().string(CACHE_CONTROL, "no-store"));
        }
    }
}
