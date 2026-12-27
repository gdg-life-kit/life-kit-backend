package com.lifekit.backend.sms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.sms.entity.SmsMessage.Failure;
import com.lifekit.backend.sms.sender.LocalSmsSender;
import com.lifekit.backend.sms.sender.SmsSender;
import com.lifekit.backend.sms.sender.TaskRequestSmsComposer;
import com.lifekit.backend.sms.service.SmsMessageService;
import com.lifekit.backend.tasklink.service.SmsTokenTestConfiguration;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:mysql:8.4:///sms_preview",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "lifekit.sms.frontend-origin=https://front.example/"
})
@Import(SmsTokenTestConfiguration.class)
@ActiveProfiles("test")
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS, scripts = "/sms/references.sql")
class SmsPreviewIntegrationTest {

    private static final Instant START = Instant.parse("2027-01-01T00:00:00Z");

    @Autowired SmsMessageService sms;
    @Autowired LocalSmsSender local;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean Clock clock;
    @MockitoSpyBean TaskRequestSmsComposer composer;
    private MockMvc mvc;
    private TaskRequestSmsComposer.Message delivered;

    @BeforeEach
    void prepare(@Autowired WebApplicationContext context, @Autowired FilterChainProxy security) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(security).build();
        when(clock.instant()).thenReturn(START);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        jdbc.update("DELETE FROM sms_messages");
        jdbc.update("DELETE FROM task_access_tokens");
        jdbc.update("UPDATE handovers SET status='ACTIVE'");
        jdbc.update("""
                UPDATE handover_tasks SET public_id=CONCAT('rq_', id), title=CONCAT('업무', id),
                    status='PENDING', share_until='2027-01-02 00:00:00'
                """);
        // 테스트에서만 모의 발송기가 실제로 만든 본문을 가로챈다.
        doAnswer(call -> {
            delivered = (TaskRequestSmsComposer.Message) call.callRealMethod();
            return delivered;
        }).when(composer).compose(any(), any());
    }

    private String send(long id) {
        delivered = null;
        assertThat(sms.dispatch(id, local)).isTrue();
        return fragmentToken();
    }

    private String fragmentToken() {
        String body = delivered.forDelivery();
        assertThat(!body.contains("소유자님께서 위급상황 담당자로 지정하셨습니다.") || body.contains("delegate") || body.contains("dummy") || body.contains("업무1")).isFalse();
        var link = URI.create(body.lines().toList().getLast());
        assertThat(link.getScheme()).isEqualTo("https");
        assertThat(link.getAuthority()).isEqualTo("front.example");
        assertThat(link.getPath()).isEqualTo("/guest/request");
        assertThat(link.getRawQuery() == null).isTrue();
        assertThat(link.getRawFragment().matches("token=[a-zA-Z0-9_-]{43}")).isTrue();
        return link.getRawFragment().substring("token=".length());
    }

    // 브라우저의 fragment 추출과 헤더 전달만 재현하고 외부 사이트에는 요청하지 않는다.
    private ResultActions preview(String token) throws Exception {
        return mvc.perform(get("/api/v1/guest/request").header("Authorization", "Bearer " + token))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void deliveredLinkCannotAuthenticateMemberRequests() throws Exception {
        String token = send(sms.enqueue(1, "dummy-a"));
        mvc.perform(get("/api/v1/handovers").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        preview(token).andExpect(status().isOk());
    }

    @Test
    void separateMessagesForOneRecipientResolveOnlyTheirOwnPreview() throws Exception {
        String first = send(sms.enqueue(1, "dummy-a"));
        String second = send(sms.enqueue(2, "dummy-a"));
        preview(first).andExpect(status().isOk())
                .andExpect(jsonPath("$.requestId").value("rq_1"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.sharedInfo").doesNotExist());
        preview(second).andExpect(status().isOk())
                .andExpect(jsonPath("$.requestId").value("rq_2"))
                .andExpect(jsonPath("$.title").value("업무2"));
    }

    @Test
    void confirmedFailureRevokesOldLinkBeforeRetry() throws Exception {
        long id = sms.enqueue(1, "dummy-a");
        sms.dispatch(id, (attempt, task, phone, token) -> {
            composer.compose("소유자", token);
            return new SmsSender.Rejected(Failure.TEMPORARY);
        });
        String previous = fragmentToken();
        preview(previous).andExpect(status().isGone());
        when(clock.instant()).thenReturn(START.plusSeconds(60));
        preview(send(id)).andExpect(status().isOk()).andExpect(jsonPath("$.requestId").value("rq_1"));
        preview(previous).andExpect(status().isGone());
    }

    @Test
    void exactExpiryBlocksPreviouslyDeliveredLink() throws Exception {
        String token = send(sms.enqueue(1, "dummy-a"));
        when(clock.instant()).thenReturn(START.plusSeconds(86400));
        preview(token).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("ACCESS_ENDED"));
    }

    @Test
    void endedHandoverBlocksPreviewEvenBeforeRevocation() throws Exception {
        String token = send(sms.enqueue(1, "dummy-a"));
        jdbc.update("UPDATE handovers SET status='ENDED'");
        preview(token).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("ACCESS_ENDED"));
    }
}
