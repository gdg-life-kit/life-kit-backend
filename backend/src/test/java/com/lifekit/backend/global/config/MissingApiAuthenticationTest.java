package com.lifekit.backend.global.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(HandoverSecurityTest.Probe.class)
@ContextConfiguration(classes = {HandoverSecurityTest.Fallback.class, HandoverSecurityConfig.class,
        HandoverSecurityTest.Probe.class})
class MissingApiAuthenticationTest {

    @MockitoBean(name = "jwtDecoder") JwtDecoder decoder;

    @Test
    void blocksMissingMemberCredentialsAndUnconfiguredLinkAuthentication(@Autowired MockMvc mvc) throws Exception {
        mvc.perform(get("/api/v1/handovers")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/guest/request")).andExpect(status().isForbidden());
    }
}
