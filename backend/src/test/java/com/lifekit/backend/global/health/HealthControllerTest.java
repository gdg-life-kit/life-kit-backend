package com.lifekit.backend.global.health;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.global.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(HealthController.class)
@Import(SecurityConfig.class)
class HealthControllerTest {

    @Autowired MockMvc mvc;

    @Test
    void exposesOnlyApplicationStatusWithoutAuthentication() throws Exception {
        mvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("{\"status\":\"UP\"}", JsonCompareMode.STRICT));
    }

    @Test
    void deniesOtherMethodsAndNestedPaths() throws Exception {
        mvc.perform(post("/health")).andExpect(status().isForbidden());
        mvc.perform(head("/health")).andExpect(status().isForbidden());
        mvc.perform(get("/health/details")).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/me")).andExpect(status().isForbidden());
    }
}
