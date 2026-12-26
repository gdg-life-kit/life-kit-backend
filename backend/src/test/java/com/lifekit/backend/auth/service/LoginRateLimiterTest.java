package com.lifekit.backend.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lifekit.backend.auth.controller.LoginController;
import com.lifekit.backend.auth.dto.LoginRequest;
import com.lifekit.backend.auth.dto.LoginResponse;
import com.lifekit.backend.auth.dto.ProfileResponse;
import com.lifekit.backend.user.entity.AccountType;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoginRateLimiterTest {

    private static final String PHONE = "01000000107";

    private AtomicLong clock;
    private LoginRateLimiter rateLimiter;
    private LoginService loginService;
    private LoginController loginController;

    private final LoginRequest successRequest =
            new LoginRequest(PHONE, "TestPassword123!");

    private final LoginRequest failureRequest =
            new LoginRequest(PHONE, "WrongPassword123!");

    @BeforeEach
    void setUp() {
        clock = new AtomicLong(0);
        rateLimiter = new LoginRateLimiter(clock::get);

        loginService = mock(LoginService.class);
        loginController = new LoginController(loginService, rateLimiter);

        LoginResponse response = new LoginResponse(
                "test-token",
                OffsetDateTime.parse("2027-01-01T00:00:00+09:00"),
                new ProfileResponse(
                        "u_test",
                        "테스트 회원",
                        "010-****-0107",
                        AccountType.GENERAL));

        when(loginService.login(successRequest)).thenReturn(response);

        when(loginService.login(failureRequest))
                .thenThrow(new AuthException(
                        401, "INVALID_CREDENTIALS", "로그인 실패"));
    }

    @Test
    void countsSuccessfulAndFailedLoginRequests() {
        for (int i = 0; i < 3; i++) {
            assertThat(loginController.login(successRequest)
                    .getStatusCode().value()).isEqualTo(200);
        }

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> loginController.login(failureRequest))
                    .isInstanceOf(AuthException.class)
                    .hasMessageContaining("로그인 실패");
        }

        assertThatThrownBy(() -> loginController.login(successRequest))
                .isInstanceOf(AuthException.class)
                .hasMessageContaining("잠시 후 다시 시도해 주세요.");

        verify(loginService, times(3)).login(successRequest);
        verify(loginService, times(2)).login(failureRequest);
    }

    @Test
    void allowsLoginAgainAfterWindowExpires() {
        for (int i = 0; i < 5; i++) {
            loginController.login(successRequest);
        }

        assertThatThrownBy(() -> loginController.login(successRequest))
                .isInstanceOf(AuthException.class)
                .hasMessageContaining("잠시 후 다시 시도해 주세요.");

        clock.addAndGet(Duration.ofMinutes(1).toNanos());

        assertThat(loginController.login(successRequest)
                .getStatusCode().value()).isEqualTo(200);

        verify(loginService, times(6)).login(successRequest);
    }
}
