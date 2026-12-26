package com.lifekit.backend.global.config;

import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationConverter;
import org.springframework.security.web.authentication.AuthenticationConverter;

final class MemberBearerConverter {

    private MemberBearerConverter() {}

    // 기본 회원 API와 인계 API가 서로 다른 Authorization 헤더를 선택하지 않도록 한다.
    static AuthenticationConverter create() {
        var bearer = new BearerTokenAuthenticationConverter();
        return request -> {
            var headers = request.getHeaders(HttpHeaders.AUTHORIZATION);
            if (headers.hasMoreElements()) {
                headers.nextElement();
                if (headers.hasMoreElements()) {
                    throw new InvalidBearerTokenException("Multiple authorization headers");
                }
            }
            return bearer.convert(request);
        };
    }
}
