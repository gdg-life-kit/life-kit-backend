package com.lifekit.backend.life.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lifekit.backend.auth.service.AuthException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

class LifeEntryUsageGuardTest {
    private LifeEntryUsageGuard guard(int count, String... profiles) {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles(profiles);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(count);
        return new LifeEntryUsageGuard(jdbc, env);
    }

    @Test
    void localOnlyAllowsZeroTables() {
        guard(0, "local").assertNotShared(1L);
    }

    @Test
    void mixedAndNonLocalProfilesRejectMissingSchema() {
        assertThatThrownBy(() -> guard(0, "local", "prod").assertNotShared(1L))
                .isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> guard(0, "prod").assertNotShared(1L))
                .isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> guard(0).assertNotShared(1L))
                .isInstanceOf(AuthException.class);
    }

    @Test
    void partialSchemaAlwaysFailsClosed() {
        for (int count : new int[]{1, 2, 3}) {
            assertThatThrownBy(() -> guard(count, "local").assertNotShared(1L))
                    .isInstanceOf(AuthException.class);
            assertThatThrownBy(() -> guard(count, "local", "prod").assertNotShared(1L))
                    .isInstanceOf(AuthException.class);
        }
    }
}
