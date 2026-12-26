package com.lifekit.backend.home.controller;

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.lifekit.backend.auth.controller.PhoneAuthExceptionHandler;
import com.lifekit.backend.home.service.HomeService;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class HomeSchemaTest {
    private static final String PATH = "/api/v1/me/home";
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final MockEnvironment environment = new MockEnvironment();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        User owner = mock(User.class);
        when(owner.getId()).thenReturn(7L);
        when(owner.getStatus()).thenReturn(UserStatus.ACTIVE);
        when(owner.getAccountType()).thenReturn(AccountType.GENERAL);
        UserRepository users = mock(UserRepository.class);
        when(users.findByPublicId("owner")).thenReturn(Optional.of(owner));
        Jwt jwt = Jwt.withTokenValue("test").header("alg", "HS256").subject("owner").build();
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(jwt, null, List.of()));
        mvc = MockMvcBuilders.standaloneSetup(new HomeController(new HomeService(users, jdbc, environment)))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new PhoneAuthExceptionHandler())
                .build();
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    private void schema(int handovers, int notifications) {
        when(jdbc.queryForObject(contains("information_schema.tables"), eq(Integer.class),
                eq("handovers"))).thenReturn(handovers);
        when(jdbc.queryForObject(contains("information_schema.tables"), eq(Integer.class),
                eq("notifications"))).thenReturn(notifications);
    }

    @Test
    void localWithoutHandoversKeepsUnreadCount() throws Exception {
        environment.setActiveProfiles("local");
        schema(0, 1);
        when(jdbc.queryForObject(contains("FROM notifications"), eq(Long.class), eq(7L)))
                .thenReturn(3L);
        mvc.perform(get(PATH)).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeHandoverIds").isArray())
                .andExpect(jsonPath("$.activeHandoverIds").isEmpty())
                .andExpect(jsonPath("$.unreadCount").value(3));
        verify(jdbc, never()).queryForList(contains("FROM handovers"), eq(String.class), eq(7L));
    }

    @Test
    void localWithoutNotificationsKeepsActiveHandovers() throws Exception {
        environment.setActiveProfiles("local");
        schema(1, 0);
        when(jdbc.queryForList(contains("FROM handovers"), eq(String.class), eq(7L)))
                .thenReturn(List.of("ho_1"));
        mvc.perform(get(PATH)).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeHandoverIds[0]").value("ho_1"))
                .andExpect(jsonPath("$.unreadCount").value(0));
        verify(jdbc, never()).queryForObject(contains("FROM notifications"), eq(Long.class), eq(7L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"local,prod", "prod"})
    void missingHandoversFails(String profiles) throws Exception {
        environment.setActiveProfiles(profiles.split(","));
        schema(0, 1);
        expectSchemaError();
    }

    @ParameterizedTest
    @ValueSource(strings = {"local,prod", "prod"})
    void missingNotificationsFails(String profiles) throws Exception {
        environment.setActiveProfiles(profiles.split(","));
        schema(1, 0);
        expectSchemaError();
    }

    private void expectSchemaError() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "local,prod", "prod"})
    void emptyTablesAreValid(String profiles) throws Exception {
        environment.setActiveProfiles(profiles.split(","));
        schema(1, 1);
        when(jdbc.queryForList(contains("FROM handovers"), eq(String.class), eq(7L)))
                .thenReturn(List.of());
        when(jdbc.queryForObject(contains("FROM notifications"), eq(Long.class), eq(7L)))
                .thenReturn(0L);
        mvc.perform(get(PATH)).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeHandoverIds").isArray())
                .andExpect(jsonPath("$.activeHandoverIds").isEmpty())
                .andExpect(jsonPath("$.unreadCount").value(0));
        verify(jdbc).queryForList(contains("FROM handovers"), eq(String.class), eq(7L));
        verify(jdbc).queryForObject(contains("FROM notifications"), eq(Long.class), eq(7L));
    }
}
