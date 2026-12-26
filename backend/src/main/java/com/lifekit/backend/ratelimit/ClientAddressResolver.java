package com.lifekit.backend.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("lifekit.rate-limit.proxy")
public class ClientAddressResolver {

    private static final int MAX_HOPS = 16;
    private final Set<InetAddress> trusted;

    // lifekit.rate-limit.proxy.trusted-addresses에는 실제 상대 주소를 오른쪽에 추가하는 프록시 IP만 등록한다.
    // 미설정 시 직접 연결만 사용한다. 전달 헤더의 중복 해석을 막으려면 server.forward-headers-strategy=none을 유지한다.
    public ClientAddressResolver(List<String> trustedAddresses) {
        trusted = trustedAddresses == null ? Set.of() : trustedAddresses.stream()
                .map(ClientAddressResolver::literal).collect(Collectors.toUnmodifiableSet());
    }

    InetAddress resolve(HttpServletRequest request) {
        InetAddress peer = literal(request.getRemoteAddr());
        if (!trusted.contains(peer)) {
            return peer;
        }
        var headers = request.getHeaders("X-Forwarded-For");
        if (headers == null || !headers.hasMoreElements()) {
            return peer;
        }
        String chain = headers.nextElement();
        if (headers.hasMoreElements() || chain == null || chain.length() > 1024) {
            return peer;
        }
        String[] hops = chain.split(",", MAX_HOPS + 1);
        if (hops.length > MAX_HOPS) {
            return peer;
        }
        // 신뢰 경계 바깥의 첫 주소에서 멈춘다. 그 왼쪽은 클라이언트가 보낸 값일 수 있다.
        for (int i = hops.length - 1; i >= 0; i--) {
            try {
                var address = literal(hops[i].trim());
                if (!trusted.contains(address)) {
                    return address;
                }
            } catch (IllegalArgumentException ignored) {
                return peer;
            }
        }
        return peer;
    }

    private static InetAddress literal(String value) {
        // DNS 조회와 인터페이스 이름 해석을 피하고, 파서 예외에 포함된 원본 주소를 전달하지 않는다.
        if (value != null && !value.contains("%")) {
            try {
                return InetAddress.ofLiteral(value);
            } catch (IllegalArgumentException ignored) {
                // 아래의 고정 메시지로 통일한다.
            }
        }
        throw new IllegalArgumentException("IP 주소 형식이 올바르지 않습니다.");
    }
}
