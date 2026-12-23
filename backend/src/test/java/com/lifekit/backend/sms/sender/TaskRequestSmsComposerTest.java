package com.lifekit.backend.sms.sender;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TaskRequestSmsComposerTest {

    @ParameterizedTest
    @ValueSource(strings = {"https://front.example", "https://front.example/"})
    void usesOnlyTheConfiguredOriginAndRedactsTheBody(String origin) {
        var token = mock(IssuedToken.class);
        when(token.forDelivery()).thenReturn(UUID.randomUUID().toString());
        var message = new TaskRequestSmsComposer(origin).compose(token);
        assertThat(message.toString()).isEqualTo("[REDACTED]");
        assertThat(message.forDelivery().endsWith("\nhttps://front.example/guest/request#token="
                + token.forDelivery())).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "http://front.example", "//front.example", "https://user@front.example",
            "https://front.example/path", "https://front.example?param", "https://front.example#part",
            "https://front.example:65536", "https://front.example:", "https://front.example\nother"})
    void rejectsInvalidOriginsWithoutEchoingThem(String origin) {
        assertThatThrownBy(() -> new TaskRequestSmsComposer(origin))
                .isInstanceOf(IllegalArgumentException.class).hasNoCause()
                .hasMessage("lifekit.sms.frontend-origin에는 HTTPS 출처만 지정해 주세요.");
    }
}
