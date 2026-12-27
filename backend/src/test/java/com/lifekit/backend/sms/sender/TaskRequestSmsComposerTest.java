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
        var message = new TaskRequestSmsComposer(origin).compose("민지", token);
        assertThat(message.forDelivery().startsWith("""
                [LIFE KIT] 비상 인계 요청 안내

                안녕하세요. 혼자 사는 분께
                비상 상황이 생겼을 때, 생활관리를
                미리 정한 분께 맡기는 서비스
                LIFE KIT입니다.

                민지님께서 위급상황 담당자로 지정하셨습니다.

                아래 링크를 열어 요청을 확인하시고,
                수락 또는 거절 의사를 밝혀주세요.
                (앱 설치·회원가입 불필요)

                https://front.example/guest/request#token=""")).isTrue();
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
