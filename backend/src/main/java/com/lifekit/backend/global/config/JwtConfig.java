package com.lifekit.backend.global.config;

import com.lifekit.backend.auth.service.MemberSessionService;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

@Configuration
public class JwtConfig {

    @Bean
    public SecretKey jwtSecretKey(
            @Value("${LIFE_KIT_JWT_SECRET}") String secret) {

        byte[] keyBytes = Base64.getDecoder().decode(secret);

        if (keyBytes.length < 32) {
            throw new IllegalArgumentException(
                    "JWT 비밀키는 최소 32바이트 이상이어야 합니다.");
        }

        return new SecretKeySpec(keyBytes, "HmacSHA256");
    }

    @Bean
    public JwtEncoder jwtEncoder(SecretKey jwtSecretKey) {
        return NimbusJwtEncoder.withSecretKey(jwtSecretKey)
                .algorithm(MacAlgorithm.HS256)
                .build();
    }

    @Bean
    public JwtDecoder jwtDecoder(
            SecretKey jwtSecretKey,
            MemberSessionService sessionService,
            UserRepository userRepository) {

        NimbusJwtDecoder decoder = NimbusJwtDecoder
                .withSecretKey(jwtSecretKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();

        OAuth2TokenValidator<Jwt> memberValidator = jwt -> {
            if (!"life-kit".equals(jwt.getClaimAsString("iss"))
                    || jwt.getAudience() == null
                    || !jwt.getAudience().contains("life-kit-member")
                    || jwt.getSubject() == null
                    || jwt.getSubject().isBlank()
                    || jwt.getSubject().length() > 64
                    || jwt.getId() == null
                    || jwt.getId().isBlank()
                    || jwt.getId().length() > 64
                    || jwt.getExpiresAt() == null
                    || !Instant.now().isBefore(jwt.getExpiresAt())) {

                return invalidToken();
            }

            if (sessionService.isRevoked(jwt.getId())) {
                return invalidToken();
            }

            boolean activeMember = userRepository
                    .findByPublicId(jwt.getSubject())
                    .map(user -> user.getStatus() == UserStatus.ACTIVE
                            && user.sessionVersion().equals(jwt.getClaimAsString("memberVersion")))
                    .orElse(false);

            if (!activeMember) {
                return invalidToken();
            }

            return OAuth2TokenValidatorResult.success();
        };

        decoder.setJwtValidator(
                new DelegatingOAuth2TokenValidator<>(
                        new JwtTimestampValidator(Duration.ZERO),
                        memberValidator));

        return decoder;
    }

    private OAuth2TokenValidatorResult invalidToken() {
        return OAuth2TokenValidatorResult.failure(
                new OAuth2Error(
                        "invalid_token",
                        "유효하지 않은 회원 인증 토큰입니다.",
                        null));
    }
}
