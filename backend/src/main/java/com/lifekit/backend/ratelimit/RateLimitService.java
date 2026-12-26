package com.lifekit.backend.ratelimit;

import java.net.InetAddress;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.EnumMap;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

@Service
@EnableConfigurationProperties({RateLimitPolicy.class, ClientAddressResolver.class})
public class RateLimitService {

    private final EnumMap<RateLimitType, SlidingWindow> windows = new EnumMap<>(RateLimitType.class);
    private final byte[] addressSalt = new byte[32];

    @Autowired
    public RateLimitService(RateLimitPolicy policy) {
        this(policy, Clock.systemUTC());
    }

    RateLimitService(RateLimitPolicy policy, Clock clock) {
        new SecureRandom().nextBytes(addressSalt);
        for (var type : RateLimitType.values()) {
            windows.put(type, new SlidingWindow(clock, policy, type));
        }
    }

    // 인증 후 #40의 멱등성 결과 조회 전에 호출한다. 키 변경·재시도·업무 롤백과 무관하게 집계한다.
    public void checkHandoverStart(long memberId) {
        checkId(RateLimitType.HAND_02, memberId);
    }

    // #29에서 검증한 토큰의 내부 ID만 사용한다. 별도의 만료·회수·업무 권한 검사는 계속 필요하다.
    public void checkTaskLink(RateLimitType type, long tokenId) {
        switch (type) {
            case LINK_01, LINK_02, LINK_04 -> checkId(type, tokenId);
            default -> throw new IllegalArgumentException("문자 링크 API의 제한 유형이 아닙니다.");
        }
    }

    private void checkId(RateLimitType type, long id) {
        if (id <= 0) {
            throw new IllegalArgumentException("인증 주체의 내부 ID가 필요합니다.");
        }
        windows.get(type).check(Long.toString(id));
    }

    // 식별할 수 없는 링크는 IP별로 합산한다. 호출자는 검증된 연결 주소만 전달한다.
    // 전달 헤더나 토큰 문자열을 받지 않고 서버 실행 중에만 유효한 식별자를 보관한다.
    public void checkInvalidLink(InetAddress clientAddress) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(addressSalt);
            windows.get(RateLimitType.INVALID_LINK)
                    .check(HexFormat.of().formatHex(digest.digest(clientAddress.getAddress())));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("주소 식별자를 생성할 수 없습니다.", exception);
        }
    }
}
