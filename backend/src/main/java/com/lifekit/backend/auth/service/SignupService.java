package com.lifekit.backend.auth.service;

import com.lifekit.backend.auth.dto.ProfileResponse;
import com.lifekit.backend.auth.dto.SignupRequest;
import com.lifekit.backend.auth.entity.PhoneVerification;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SignupService {

    private final UserRepository userRepository;
    private final PhoneVerificationService verificationService;
    private final PasswordEncoder passwordEncoder;
    private final JdbcTemplate jdbcTemplate;
    private final String termsVersion;
    private final String privacyVersion;

    public SignupService(
            UserRepository userRepository,
            PhoneVerificationService verificationService,
            PasswordEncoder passwordEncoder,
            JdbcTemplate jdbcTemplate,
            @Value("${LIFE_KIT_TERMS_VERSION:}") String termsVersion,
            @Value("${LIFE_KIT_PRIVACY_VERSION:}") String privacyVersion) {

        this.userRepository = userRepository;
        this.verificationService = verificationService;
        this.passwordEncoder = passwordEncoder;
        this.jdbcTemplate = jdbcTemplate;
        this.termsVersion = termsVersion;
        this.privacyVersion = privacyVersion;
    }

    @Transactional
    public ProfileResponse signup(SignupRequest request) {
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
                verificationService.consumeSignupProof(request.proofToken());

        String phone = verification.getPhoneNumber();

        if (userRepository.existsByPhoneNumber(phone)) {
            throw phoneInUse();
        }

        User user = new User(
                request.name().strip(),
                phone,
                passwordEncoder.encode(request.password()),
                AccountType.GENERAL,
                verification.getVerifiedAt());

        User savedUser;
        try {
            savedUser = userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            // A concurrent signup may insert the same phone after the existence check.
            if (isDuplicatePhone(e)) {
                throw phoneInUse();
            }
            throw e;
        }

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        saveConsent(savedUser.getId(), "TERMS", termsVersion, now);
        saveConsent(savedUser.getId(), "PRIVACY", privacyVersion, now);

        return new ProfileResponse(
                savedUser.getPublicId(),
                savedUser.getName(),
                maskPhone(phone),
                savedUser.getAccountType());
    }

    private boolean isDuplicatePhone(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation) {
                String name = violation.getConstraintName();
                if (name != null) {
                    String key = name.substring(name.lastIndexOf('.') + 1);
                    if ("uk_users_phone_number".equalsIgnoreCase(key)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private AuthException phoneInUse() {
        return new AuthException(
                409, "PHONE_IN_USE", "이미 가입된 휴대폰 번호입니다.");
    }

    private void saveConsent(
            Long userId, String type, String version, LocalDateTime now) {

        jdbcTemplate.update(
                """
                INSERT INTO user_consents
                (user_id, consent_type, policy_version, agreed, agreed_at)
                VALUES (?, ?, ?, ?, ?)
                """,
                userId, type, version, true, now);
    }

    private String maskPhone(String phone) {
        return phone.substring(0, 3)
                + "-****-"
                + phone.substring(phone.length() - 4);
    }
}
