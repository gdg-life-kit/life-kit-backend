package com.lifekit.backend.sms.sender;

import com.lifekit.backend.tasklink.service.TaskAccessTokenService.IssuedToken;
import java.net.URI;
import java.net.URISyntaxException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TaskRequestSmsComposer {

    private static final String TEMPLATE = """
            [LIFE KIT] 비상 인계 요청 안내

            안녕하세요. 혼자 사는 분께
            비상 상황이 생겼을 때, 생활관리를
            미리 정한 분께 맡기는 서비스
            LIFE KIT입니다.

            %s님께서 위급상황 담당자로 지정하셨습니다.

            아래 링크를 열어 요청을 확인하시고,
            수락 또는 거절 의사를 밝혀주세요.
            (앱 설치·회원가입 불필요)

            %s""";

    private final String linkPrefix;

    public TaskRequestSmsComposer(
            @Value("${lifekit.sms.frontend-origin:https://life-kit-front.vercel.app}") String origin) {
        // 요청 헤더나 수신자 입력으로 링크 목적지를 결정하지 않는다.
        try {
            var uri = new URI(origin);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"))
                    || uri.getPort() == 0 || uri.getPort() > 65535 || uri.getRawAuthority().endsWith(":")) {
                throw invalidOrigin();
            }
            // URL 쿼리에 토큰을 넣지 않는다. 프론트가 fragment를 읽어 API의 Bearer 헤더에 전달한다.
            linkPrefix = uri.resolve("/guest/request#token=").toString();
        } catch (URISyntaxException ignored) {
            // 예외 원문에 잘못 입력된 설정값이 포함될 수 있다.
            throw invalidOrigin();
        }
    }

    private static IllegalArgumentException invalidOrigin() {
        return new IllegalArgumentException("lifekit.sms.frontend-origin에는 HTTPS 출처만 지정해 주세요.");
    }

    public Message compose(String ownerName, IssuedToken token) {
        // #29에서 URL-safe Base64(패딩 없음)로 발급한 업무별 토큰만 사용한다.
        if (ownerName == null || ownerName.isBlank() || ownerName.matches("(?s).*[\\p{C}\\p{Zl}\\p{Zp}].*")) {
            throw new IllegalArgumentException("문자에 사용할 이름을 확인해 주세요.");
        }
        return new Message(TEMPLATE.formatted(ownerName.strip(), linkPrefix + token.forDelivery()));
    }

    public static final class Message {
        private final String body;

        private Message(String body) {
            this.body = body;
        }

        public String forDelivery() {
            return body;
        }

        @Override
        public String toString() {
            return "[REDACTED]";
        }
    }
}
