
package com.lifekit.backend.task.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lifekit.backend.auth.service.AuthException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

class TaskUsageGuardTest {

    private JdbcTemplate jdbcTemplate;
    private Environment environment;
    private TaskUsageGuard guard;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        environment = mock(Environment.class);
        guard = new TaskUsageGuard(jdbcTemplate, environment);
    }

    private void setTableCount(int count) {
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class)))
                .thenReturn(count);
    }

    @Test
    void localProfileAloneAllowsMissingHandoverTables() {
        when(environment.getActiveProfiles())
                .thenReturn(new String[]{"local"});
        setTableCount(0);

        guard.assertNotInUse(1L);
    }

    @Test
    void localAndProdProfilesDoNotAllowMissingTables() {
        when(environment.getActiveProfiles())
                .thenReturn(new String[]{"local", "prod"});
        setTableCount(0);

        assertThatThrownBy(() -> guard.assertNotInUse(1L))
                .isInstanceOf(AuthException.class);
    }

    @Test
    void prodProfileDoesNotAllowMissingTables() {
        when(environment.getActiveProfiles())
                .thenReturn(new String[]{"prod"});
        setTableCount(0);

        assertThatThrownBy(() -> guard.assertNotInUse(1L))
                .isInstanceOf(AuthException.class);
    }

    @Test
    void partialHandoverTablesDoNotAllowBypass() {
        when(environment.getActiveProfiles())
                .thenReturn(new String[]{"local"});
        setTableCount(2);

        assertThatThrownBy(() -> guard.assertNotInUse(1L))
                .isInstanceOf(AuthException.class);
    }
}
