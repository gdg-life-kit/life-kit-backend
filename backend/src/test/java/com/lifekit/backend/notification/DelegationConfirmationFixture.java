package com.lifekit.backend.notification;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lifekit.backend.auth.service.VerificationSmsSender;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** 수락 후 인증까지 완료해야 연결 완료 알림과 업무 권한이 생성된다. */
public final class DelegationConfirmationFixture {

    private DelegationConfirmationFixture() {}

    public static void confirm(MockMvc mvc, VerificationSmsSender sms, String authorization,
                               String phone, String delegationId) throws Exception {
        String sent = mvc.perform(post("/api/v1/auth/challenges")
                        .header("Authorization", authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"%s","purpose":"DELEGATION_CONFIRM","delegationId":"%s"}
                                """.formatted(phone, delegationId)))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String challengeId = JsonPath.read(sent, "$.challengeId");
        var code = ArgumentCaptor.forClass(String.class);
        verify(sms).sendCode(eq(phone), code.capture());

        String verified = mvc.perform(post("/api/v1/auth/verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"challengeId":"%s","code":"%s"}
                                """.formatted(challengeId, code.getValue())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String proof = JsonPath.read(verified, "$.proofToken");
        mvc.perform(post("/api/v1/delegations/{id}/verify", delegationId)
                        .header("Authorization", authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"proofToken":"%s"}
                                """.formatted(proof)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }
}
