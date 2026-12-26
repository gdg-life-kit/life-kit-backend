package com.lifekit.backend.life.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.auth.service.JwtTokenService;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "spring.datasource.url=${TEST_DB_URL}",
        "spring.datasource.username=${TEST_DB_USERNAME}",
        "spring.datasource.password=${TEST_DB_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=true",
        "AUTH_OTP_SECRET=test-only-secret-for-phone-verification",
        "LIFE_KIT_JWT_SECRET=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "LIFE_KIT_DATA_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
})
@AutoConfigureMockMvc
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(named = "TEST_DB_URL",
        matches = "jdbc:mysql://[^/]+/life_kit_test(?:\\?.*)?")
class LifeEntrySessionTest {
    private static final String PATH = "/api/v1/me/life-entries";

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate jdbc;
    private User owner;
    private Jwt jwt;
    private String bearer;

    @BeforeEach
    void createOwner() {
        String phone = "010" + ThreadLocalRandom.current().nextInt(10000000, 100000000);
        owner = users.saveAndFlush(new User("owner", phone, "test-hash",
                AccountType.GENERAL, LocalDateTime.now(ZoneOffset.UTC)));
        jwt = tokens.issue(owner.getPublicId());
        bearer = "Bearer " + jwt.getTokenValue();
    }

    @Test
    void storedEntriesAreEncryptedAndReadBackAfterCreateAndUpdate() throws Exception {
        String result = mvc.perform(post(PATH).header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                            {"category":"PET","label":"Feeding place","value":"Kitchen cabinet"}
                            """))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(result, "$.entryId");
        checkStoredAndRead(id, "Feeding place", "Kitchen cabinet");

        mvc.perform(put(PATH + "/" + id).header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                            {"category":"PET","label":"New feeding place","value":"Hallway shelf"}
                            """))
                .andExpect(status().isOk());
        checkStoredAndRead(id, "New feeding place", "Hallway shelf");

        mvc.perform(delete(PATH + "/" + id).header("Authorization", bearer))
                .andExpect(status().isNoContent());
        mvc.perform(get(PATH).header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM life_entries WHERE public_id = ?",
                Integer.class, id)).isZero();
    }

    private void checkStoredAndRead(String id, String label, String value) throws Exception {
        var row = jdbc.queryForMap("""
                SELECT label_ciphertext, value_ciphertext FROM life_entries
                WHERE public_id = ? AND owner_id = ?
                """, id, owner.getId());
        assertThat((String) row.get("label_ciphertext")).startsWith("v1:").doesNotContain(label);
        assertThat((String) row.get("value_ciphertext")).startsWith("v1:").doesNotContain(value);
        mvc.perform(get(PATH).header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].entryId").value(id))
                .andExpect(jsonPath("$.items[0].label").value(label))
                .andExpect(jsonPath("$.items[0].value").value(value));
    }

    @Test
    void anonymousAndLoggedOutSessionsAreRejected() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        mvc.perform(delete("/api/v1/auth/session").header("Authorization", bearer))
                .andExpect(status().isNoContent());
        mvc.perform(get(PATH).header("Authorization", bearer))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
    }

    @Test
    void lifeEntryErrorsUseTheCommonHandler() throws Exception {
        mvc.perform(post(PATH).header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        mvc.perform(delete(PATH + "/li_missing").header("Authorization", bearer))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @AfterEach
    void cleanUp() {
        if (jwt != null) {
            jdbc.update("DELETE FROM revoked_member_sessions WHERE token_id = ?", jwt.getId());
        }
        if (owner != null) {
            jdbc.update("DELETE FROM life_entries WHERE owner_id = ?", owner.getId());
            users.deleteById(owner.getId());
        }
    }
}
