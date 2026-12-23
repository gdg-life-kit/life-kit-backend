package com.lifekit.backend.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;

class CorsConfigTest {

    private final MockEnvironment env = new MockEnvironment();

    private CorsConfiguration api() {
        return new CorsConfig().corsConfigurationSource(env)
                .getCorsConfiguration(new MockHttpServletRequest("GET", "/api/v1/me"));
    }

    @Test
    void localDefaultRequiresOnlyLocalProfile() {
        assertThat(api().getAllowedOrigins()).containsExactly("https://life-kit-front.vercel.app");
        env.setActiveProfiles("local");
        assertThat(api().getAllowedOrigins()).containsExactly("https://life-kit-front.vercel.app", "http://localhost:5173");
        env.setActiveProfiles("local", "prod");
        assertThat(api().getAllowedOrigins()).doesNotContain("http://localhost:5173");
    }

    @Test
    void explicitListReplacesDefaults() {
        env.setActiveProfiles("local");
        env.setProperty("CORS_ALLOWED_ORIGINS", "https://a.example, http://127.0.0.1:9000,https://a.example");
        env.setProperty("CORS_MAX_AGE", "600");
        var config = api();
        assertThat(config.getAllowedOrigins()).containsExactly("https://a.example", "http://127.0.0.1:9000");
        assertThat(config.getMaxAge()).isEqualTo(600L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "*", "null", "https://*.vercel.app", "https://a.example,",
            "https://user@a.example", "https://a.example/path", "https://a.example?x=1",
            "https://a.example#part", "https://a.example:65536", "https://a.example:",
            "http://localhost:5173", "https://localhost:5173", "http://a.example", "invalid input"})
    void rejectsInvalidOrigins(String value) {
        env.setProperty("CORS_ALLOWED_ORIGINS", value);
        assertThatThrownBy(this::api).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CORS_ALLOWED_ORIGINS").hasNoCause();
    }

    @Test
    void rejectsNegativeCacheTime() {
        env.setProperty("CORS_MAX_AGE", "-1");
        assertThatThrownBy(this::api).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CORS_MAX_AGE");
    }
}
