package com.lifekit.backend.accesslog.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.accesslog.web.AccessLogExceptionHandler;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class AccessLogExceptionHandlerTest {

    // #54의 실제 조회 API를 등록하지 않고 열람 서비스의 오류 응답 계약만 검증한다.
    @RestController
    static class Probe {
        private final AccessLogException.Code code;

        Probe(AccessLogException.Code code) {
            this.code = code;
        }

        @GetMapping("/api/v1/guest/request/work")
        void read() {
            throw new AccessLogException(code);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "INVALID_LINK,401,유효하지 않은 문자 링크입니다.",
            "REQUEST_FORBIDDEN,403,현재 상태에서는 이 업무에 접근할 수 없습니다.",
            "ACCESS_ENDED,410,공유 기한이 지났거나 인계가 종료되었습니다.",
            "INTERNAL_ERROR,500,요청을 처리하지 못했습니다."
    })
    void returnsOnlyApiErrorAndPreventsCaching(AccessLogException.Code code, int statusCode, String message)
            throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new Probe(code))
                .setControllerAdvice(new AccessLogExceptionHandler()).build();
        var response = mvc.perform(get("/api/v1/guest/request/work"))
                .andExpect(status().is(statusCode))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(code.name()))
                .andExpect(jsonPath("$.message").value(message))
                .andExpect(jsonPath("$.traceId").isNotEmpty())
                .andReturn().getResponse();
        var body = tools.jackson.databind.json.JsonMapper.builder().build().readTree(response.getContentAsByteArray());
        assertThat(body.size()).isEqualTo(3);
        assertThat(body.get("traceId").asString()).matches("[A-Za-z0-9_-]{1,64}");
    }
}
