package com.lifekit.backend.idempotency.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;

@SpringBootTest(properties = {
        "spring.flyway.locations=classpath:db/migration",
        "spring.flyway.target=3",
        "spring.datasource.url=jdbc:tc:mysql:8.4:///idempotency_http",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver"
})
@Import(IdempotencyHttpTest.Probe.class)
@Transactional
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS,
        scripts = {"/idempotency/references.sql", "/db/migration/V14__create_idempotency_keys.sql"})
class IdempotencyHttpTest {

    private static final String HEADER = "Idempotency-Key";
    // 실제 업무 컨트롤러와 함께 로드해도 멱등성 헤더 검증 경로가 겹치지 않게 한다.
    private static final String START = "/test/idempotency/delegations/dl_a/handovers";
    private static final String END = "/test/idempotency/handovers/ho_a/end";
    private static final String PROGRESS = "/test/idempotency/guest/request/records";
    private final String key = UUID.randomUUID().toString();
    private MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setup(@Autowired WebApplicationContext context) {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void requiresOnlyOneHeaderAndNeverUsesQueryParameters() throws Exception {
        error(post(END).param(HEADER, key), 400, "INVALID_INPUT");
        error(post(END).header(HEADER, key, key), 400, "INVALID_INPUT");
        error(post(END).header(HEADER, key + "," + key), 400, "INVALID_INPUT");
        mvc.perform(get("/test/idempotency/guest/request")).andExpect(status().isOk());
        assertThat(count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "1-2-3-4-5", "invalid", "00000000000000000000000000000000"})
    void rejectsInvalidKeysBeforeClaim(String invalid) throws Exception {
        error(post(END).header(HEADER, invalid), 400, "INVALID_INPUT");
        assertThat(count()).isZero();
    }

    @Test
    void normalizesKeysAndBodiesButKeepsOperationsSeparate() throws Exception {
        mvc.perform(json(START, "{\"taskIds\":[\"tk_a\"],\"settingsVersion\":1}")
                .header(HEADER, key.toUpperCase())).andExpect(content().string("false"));
        mvc.perform(json(START, "{\"settingsVersion\":1,\"taskIds\":[\"tk_a\"]}")
                .header(HEADER, key)).andExpect(content().string("true"));
        mvc.perform(post(END).header(HEADER, key)).andExpect(content().string("false"));
        mvc.perform(post(END).header(HEADER, key)).andExpect(content().string("true"));
        mvc.perform(json(PROGRESS, "{}").header(HEADER, key)).andExpect(content().string("false"));
        assertThat(count()).isEqualTo(3);
        assertThat(IdempotencyHeader.from(new String[]{key}).toString()).doesNotContain(key);
    }

    @Test
    void rejectsChangedBodyAndDoesNotEchoInput() throws Exception {
        mvc.perform(json(PROGRESS, "{}").header(HEADER, key)).andExpect(status().isOk());
        error(json(PROGRESS, "{\"memo\":\"private-marker\"}").header(HEADER, key), 409, "IDEMPOTENCY_KEY_REUSED");
    }

    @ParameterizedTest
    @CsvSource({"TASK_NOT_ALLOWED,403", "FORBIDDEN,403", "REQUEST_FORBIDDEN,403",
            "WORK_COMPLETED,409", "ACCESS_ENDED,410"})
    void mapsPolicyErrors(IdempotencyException.Code code, int status) throws Exception {
        error(post("/test/policy/" + code), status, code.name());
    }

    private int count() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_keys", Integer.class);
    }

    private MockHttpServletRequestBuilder json(String path, String body) {
        return post(path).contentType("application/json").content(body);
    }

    private void error(MockHttpServletRequestBuilder request, int statusCode, String code) throws Exception {
        var response = mvc.perform(request).andExpect(status().is(statusCode))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.traceId").isNotEmpty()).andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain(key, "private-marker");
    }

    // 인증 주체와 업무 결과만 대체한다. 헤더 바인딩, 키 선점과 기존 결과 검증은 실제 구현을 사용한다.
    @TestComponent
    @RestController
    static class Probe {
        private final IdempotencyService service;

        Probe(IdempotencyService service) {
            this.service = service;
        }

        @PostMapping("/test/idempotency/delegations/{id}/handovers")
        boolean start(IdempotencyHeader header, @PathVariable String id, @RequestBody JsonNode body) {
            return service.execute(header.start(1, id, body), () -> {}, () -> 2).replayed();
        }

        @PostMapping("/test/idempotency/handovers/{id}/end")
        boolean end(IdempotencyHeader header, @PathVariable String id) {
            return service.execute(header.end(1, id), () -> {}, () -> 1).replayed();
        }

        @PostMapping(PROGRESS)
        boolean progress(IdempotencyHeader header, @RequestBody JsonNode body) {
            return service.execute(header.progress(1, body), () -> {}, () -> 4).replayed();
        }

        @PostMapping("/test/policy/{code}")
        void denied(@PathVariable IdempotencyException.Code code) {
            throw new IdempotencyException(code);
        }

        @GetMapping("/test/idempotency/guest/request")
        void preview() {}
    }
}
