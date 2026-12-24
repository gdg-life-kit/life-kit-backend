package com.lifekit.backend.ratelimit;

import static org.assertj.core.api.Assertions.*;

import java.net.InetAddress;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientAddressResolverTest {

    private static final String PEER = "192.0.2.1";
    private final ClientAddressResolver resolver = new ClientAddressResolver(List.of(PEER, "2001:db8::1"));
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @Test
    void ignoresAllForwardingHeadersByDefaultAndForUnknownPeers() {
        request.setRemoteAddr(PEER);
        request.addHeader("Forwarded", "for=192.0.2.3");
        request.addHeader("X-Real-IP", "192.0.2.4");
        request.addHeader("X-Forwarded-For", "192.0.2.5");
        assertThat(new ClientAddressResolver(null).resolve(request)).isEqualTo(InetAddress.ofLiteral(PEER));
        request.setRemoteAddr("192.0.2.9");
        assertThat(resolver.resolve(request)).isEqualTo(InetAddress.ofLiteral("192.0.2.9"));
    }

    @Test
    void walksTrustedHopsFromRightAndNormalizesIpv6() {
        request.setRemoteAddr(PEER);
        request.addHeader("X-Forwarded-For", "192.0.2.6, 2001:db8:0:0:0:0:0:2, 2001:db8::1");
        assertThat(resolver.resolve(request)).isEqualTo(InetAddress.ofLiteral("2001:db8::2"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "host.invalid", "192.0.2.4:123", "192.0.2.4,", "192.0.2.4, unknown",
            "2001:db8::1", "fe80::1%eth0"})
    void ambiguousOrUnusableChainFallsBackToPeer(String chain) {
        request.setRemoteAddr(PEER);
        request.addHeader("X-Forwarded-For", chain);
        assertThat(resolver.resolve(request)).isEqualTo(InetAddress.ofLiteral(PEER));
    }

    @Test
    void rejectsDuplicateHeadersAndExcessiveChains() {
        request.setRemoteAddr(PEER);
        request.addHeader("X-Forwarded-For", "192.0.2.6");
        request.addHeader("X-Forwarded-For", "192.0.2.7");
        assertThat(resolver.resolve(request)).isEqualTo(InetAddress.ofLiteral(PEER));
        request.removeHeader("X-Forwarded-For");
        request.addHeader("X-Forwarded-For", "192.0.2.6,".repeat(16) + "192.0.2.7");
        assertThat(resolver.resolve(request)).isEqualTo(InetAddress.ofLiteral(PEER));
    }

    @Test
    void invalidTrustedAddressFailsConfigurationWithoutEchoingIt() {
        assertThatThrownBy(() -> new ClientAddressResolver(List.of("proxy.invalid")))
                .isInstanceOf(IllegalArgumentException.class).hasNoCause().hasMessageNotContaining("proxy.invalid");
    }
}
