package com.lifekit.backend.auth.service;

import com.lifekit.backend.auth.dto.DelegateAuthRequest;
import com.lifekit.backend.auth.dto.LoginResponse;
import com.lifekit.backend.auth.dto.ProfileResponse;
import com.lifekit.backend.auth.entity.PhoneVerification;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DelegateAuthService {

    private final UserRepository userRepository;
    private final PhoneVerificationService verificationService;
    private final JwtTokenService jwtTokenService;
    private final JdbcTemplate jdbcTemplate;
    private final String termsVersion;
    private final String privacyVersion;
    private final DelegateAuthRateLimiter rateLimiter;

    public DelegateAuthService(
            UserRepository userRepository,
            PhoneVerificationService verificationService,
            JwtTokenService jwtTokenService,
            DelegateAuthRateLimiter rateLimiter,
            JdbcTemplate jdbcTemplate,
            @Value("${LIFE_KIT_TERMS_VERSION:}") String termsVersion,
            @Value("${LIFE_KIT_PRIVACY_VERSION:}") String privacyVersion) {

        this.userRepository = userRepository;
        this.verificationService = verificationService;
        this.jwtTokenService = jwtTokenService;
        this.jdbcTemplate = jdbcTemplate;
        this.termsVersion = termsVersion;
        this.privacyVersion = privacyVersion;
        this.rateLimiter = rateLimiter;
    }

    @Transactional
    public LoginResponse authenticate(DelegateAuthRequest request) {
        if (!Boolean.TRUE.equals(request.termsAccepted())
                || !Boolean.TRUE.equals(request.privacyAccepted())) {
            throw new AuthException(
                    400, "INVALID_INPUT", "필수 약관에 동의해야 합니다.");
        }

        if (termsVersion.isBlank() || privacyVersion.isBlank()) {
            throw new AuthException(
                    500, "INTERNAL_ERROR", "약관 설정이 준비되지 않았습니다.");
        }

        PhoneVerification verification =
                verificationService.consumeDelegateProof(request.proofToken());

        String phone = verification.getPhoneNumber();
        rateLimiter.checkPhone(phone);

        User user = userRepository.findByPhoneNumber(phone).orElse(null);

        if (user == null) {
            user = new User(
                    request.name().strip(),
                    phone,
                    null,
                    AccountType.DELEGATE_ONLY,
                    verification.getVerifiedAt());

            user = userRepository.saveAndFlush(user);
        } else {
            if (user.getAccountType() == AccountType.GENERAL) {
                throw new AuthException(
                        409,
                        "GENERAL_ACCOUNT_EXISTS",
                        "일반 회원으로 가입된 번호입니다.");
            }

            if (user.getStatus() != UserStatus.ACTIVE) {
                throw new AuthException(
                        400, "INVALID_INPUT", "사용할 수 없는 계정입니다.");
            }
        }

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        verification.bind(user.getId(), null);
        saveConsent(user.getId(), "TERMS", termsVersion, now);
        saveConsent(user.getId(), "PRIVACY", privacyVersion, now);

        Jwt jwt = jwtTokenService.issue(user.getPublicId());

        ProfileResponse member = new ProfileResponse(
                user.getPublicId(),
                user.getName(),
                maskPhone(phone),
                user.getAccountType());

        return new LoginResponse(
                jwt.getTokenValue(),
                jwt.getExpiresAt().atOffset(ZoneOffset.ofHours(9)),
                member);
    }

    private void saveConsent(
            Long userId,
            String type,
            String version,
            LocalDateTime now) {

        jdbcTemplate.update(
                """
                INSERT INTO user_consents
                (user_id, consent_type, policy_version, agreed, agreed_at)
                VALUES (?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE agreed = TRUE, agreed_at = ?
                """,
                userId, type, version, true, now, now);
    }

    private String maskPhone(String phone) {
        return phone.substring(0, 3)
                + "-****-"
                + phone.substring(phone.length() - 4);
    }
}
