package com.lifekit.backend.ratelimit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.handover.start.service.StartException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class HandoverStartRateLimiterTest {

    private final RateLimitService limits = mock(RateLimitService.class);
    private final HandoverStartRateLimiter start = new HandoverStartRateLimiter(
            new RequestRateLimiter(limits, mock(ClientAddressResolver.class), new MockHttpServletRequest()));

    @Test
    void checksAuthenticatedMemberOncePerRequest() {
        start.check(7);
        start.check(7);
        verify(limits).checkHandoverStart(7);
        assertThatThrownBy(() -> start.check(8)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void repeatedChecksStayBlocked() {
        doThrow(new RateLimitExceededException(60)).when(limits).checkHandoverStart(7);
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> start.check(7)).isInstanceOfSatisfying(StartException.class,
                    e -> assertThat(e.getCode()).isEqualTo(StartException.Code.TOO_MANY_REQUESTS));
        }
        verify(limits).checkHandoverStart(7);
    }
}
