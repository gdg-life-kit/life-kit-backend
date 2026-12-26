package com.lifekit.backend.auth.service;

import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

@Service
public class JwtTokenService {

    private static final long ACCESS_TOKEN_EXPIRATION_SECONDS = 3600;

    private final JwtEncoder jwtEncoder;
    private final UserRepository users;

    public JwtTokenService(JwtEncoder jwtEncoder, UserRepository users) {
        this.jwtEncoder = jwtEncoder;
        this.users = users;
    }

    // 공개 ID만 가진 호출자도 회원 버전을 생략하지 않고 현재 활성 계정으로 발급한다.
    public Jwt issue(String publicId) {
        return issue(users.findByPublicId(publicId)
                .orElseThrow(() -> new IllegalArgumentException("활성 회원이 필요합니다.")));
    }

    public Jwt issue(User user) {
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new IllegalArgumentException("활성 회원이 필요합니다.");
        }
        Instant now = Instant.now();

        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("life-kit")
                .subject(user.getPublicId())
                .claim("memberVersion", user.sessionVersion())
                .audience(List.of("life-kit-member"))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(ACCESS_TOKEN_EXPIRATION_SECONDS))
                .id(UUID.randomUUID().toString())
                .build();

        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();

        return jwtEncoder.encode(
                JwtEncoderParameters.from(header, claims));
    }
}
