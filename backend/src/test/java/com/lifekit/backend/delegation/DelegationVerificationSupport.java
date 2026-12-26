package com.lifekit.backend.delegation;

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

public final class DelegationVerificationSupport {
    private DelegationVerificationSupport() {}

    public static void confirm(MockMvc mockMvc, VerificationSmsSender sms, String authorization,
                               String phone, String delegationId) throws Exception {
        String sent = mockMvc.perform(post("/api/v1/auth/challenges")
                        .header("Authorization", authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phone":"%s","purpose":"DELEGATION_CONFIRM","delegationId":"%s"}
                                """.formatted(phone, delegationId)))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String challengeId = JsonPath.read(sent, "$.challengeId");
        var code = ArgumentCaptor.forClass(String.class);
        verify(sms).sendCode(eq(phone), code.capture());
        String verified = mockMvc.perform(post("/api/v1/auth/verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"challengeId":"%s","code":"%s"}
                                """.formatted(challengeId, code.getValue())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String proof = JsonPath.read(verified, "$.proofToken");
        mockMvc.perform(post("/api/v1/delegations/" + delegationId + "/verify")
                        .header("Authorization", authorization)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"proofToken":"%s"}
                                """.formatted(proof)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
    }
}
