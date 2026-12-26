package com.lifekit.backend.auth.kakao.service;

import com.lifekit.backend.auth.dto.LoginResponse;
import com.lifekit.backend.auth.entity.PhoneVerification;
import com.lifekit.backend.auth.kakao.dto.KakaoLinkRequest;
import com.lifekit.backend.auth.kakao.dto.KakaoSignupRequest;
import com.lifekit.backend.auth.kakao.entity.KakaoAccount;
import com.lifekit.backend.auth.kakao.entity.KakaoSignupToken;
import com.lifekit.backend.auth.kakao.repository.KakaoAccountRepository;
import com.lifekit.backend.auth.kakao.repository.KakaoSignupTokenRepository;
import com.lifekit.backend.auth.service.AccountService;
import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.auth.service.PhoneVerificationService;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.LocalDateTime;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KakaoSignupService {

    private final AccountService accounts;
    private final UserRepository userRepository;
    private final KakaoAccountRepository accountRepository;
    private final KakaoSignupTokenRepository tokenRepository;
    private final PhoneVerificationService verificationService;
    private final KakaoMemberService memberService;
    private final JdbcTemplate jdbcTemplate;
    private final String termsVersion;
    private final String privacyVersion;

    public KakaoSignupService(
            AccountService accounts,
            UserRepository userRepository,
            KakaoAccountRepository accountRepository,
            KakaoSignupTokenRepository tokenRepository,
            PhoneVerificationService verificationService,
            KakaoMemberService memberService,
            JdbcTemplate jdbcTemplate,
            @Value("${LIFE_KIT_TERMS_VERSION:}") String termsVersion,
            @Value("${LIFE_KIT_PRIVACY_VERSION:}") String privacyVersion) {

        this.accounts = accounts;
        this.userRepository = userRepository;
        this.accountRepository = accountRepository;
        this.tokenRepository = tokenRepository;
        this.verificationService = verificationService;
        this.memberService = memberService;
        this.jdbcTemplate = jdbcTemplate;
        this.termsVersion = termsVersion;
        this.privacyVersion = privacyVersion;
    }

    @Transactional
    public LoginResponse signup(KakaoSignupRequest request) {
        validateRequest(request);

        if (!KakaoTokenUtil.isValidToken(request.signupToken())) {
            throw expiredToken();
        }

        KakaoSignupToken token = tokenRepository
                .findByTokenHash(KakaoTokenUtil.hash(request.signupToken()))
                .orElseThrow(this::expiredToken);

        LocalDateTime now = KakaoTokenUtil.now();
        if (!token.isAvailable(now)) {
            throw expiredToken();
        }

        Long kakaoUserId = token.getKakaoUserId();

        if (accountRepository.existsByKakaoUserId(kakaoUserId)) {
            throw expiredToken();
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
                null,
                AccountType.GENERAL,
                verification.getVerifiedAt());

        User savedUser;

        try {
            savedUser = userRepository.saveAndFlush(user);

            accountRepository.saveAndFlush(
                    new KakaoAccount(savedUser, kakaoUserId));

        } catch (DataIntegrityViolationException e) {
            if (hasConstraint(e, "uk_users_phone_number")) {
                throw phoneInUse();
            }

            if (hasConstraint(e, "uk_kakao_accounts_kakao_user")) {
                throw expiredToken();
            }

            throw e;
        }

        saveConsent(savedUser.getId(), "TERMS", termsVersion, now);
        saveConsent(savedUser.getId(), "PRIVACY", privacyVersion, now);

        token.consume(now);
        tokenRepository.saveAndFlush(token);

        return memberService.issueSession(savedUser);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public LoginResponse link(KakaoLinkRequest request) {
        if (!request.consent()) {
            throw new AuthException(400, "INVALID_INPUT", "계정 연결 동의가 필요합니다.");
        }
        if (!KakaoTokenUtil.isValidToken(request.signupToken())) throw expiredToken();
        var token = tokenRepository.findByTokenHash(KakaoTokenUtil.hash(request.signupToken()))
                .orElseThrow(this::expiredToken);
        if (!token.isAvailable(KakaoTokenUtil.now())) throw expiredToken();

        // Lock the existing member before consuming the account-bound phone proof.
        User user = accounts.verifyKakaoLink(request.proofToken(), request.password());
        Long kakaoId = token.getKakaoUserId();
        if (accountRepository.existsByUser_Id(user.getId())
                || accountRepository.existsByKakaoUserId(kakaoId)) throw linkConflict();
        try {
            accountRepository.saveAndFlush(new KakaoAccount(user, kakaoId));
        } catch (DataIntegrityViolationException e) {
            if (hasConstraint(e, "uk_kakao_accounts_user")
                    || hasConstraint(e, "uk_kakao_accounts_kakao_user")) throw linkConflict();
            throw e;
        }
        // A unique index or member lock may have blocked until after expiry.
        var now = KakaoTokenUtil.now();
        if (!token.isAvailable(now)) throw expiredToken();
        token.consume(now);
        return memberService.issueSession(user);
    }

    private AuthException linkConflict() {
        return new AuthException(409, "KAKAO_LINK_CONFLICT", "이미 연결된 계정입니다.");
    }

    private void validateRequest(KakaoSignupRequest request) {
        if (request.name() == null
                || request.name().isBlank()
                || !Boolean.TRUE.equals(request.termsAccepted())
                || !Boolean.TRUE.equals(request.privacyAccepted())) {

            throw new AuthException(
                    400,
                    "INVALID_INPUT",
                    "입력값과 필수 약관 동의를 확인해 주세요.");
        }

        if (termsVersion.isBlank() || privacyVersion.isBlank()) {
            throw new AuthException(
                    500,
                    "INTERNAL_ERROR",
                    "약관 설정이 준비되지 않았습니다.");
        }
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
                """,
                userId, type, version, true, now);
    }

    private boolean hasConstraint(Throwable error, String expected) {
        Throwable cause = error;

        while (cause != null) {
            if (cause instanceof ConstraintViolationException violation) {
                String name = violation.getConstraintName();

                if (name != null
                        && (name.equalsIgnoreCase(expected)
                        || name.toLowerCase(java.util.Locale.ROOT)
                        .endsWith("." + expected))) {

                    return true;
                }
            }

            cause = cause.getCause();
        }

        return false;
    }

    private AuthException phoneInUse() {
        return new AuthException(
                409,
                "PHONE_IN_USE",
                "이미 가입된 휴대폰 번호입니다.");
    }

    private AuthException expiredToken() {
        return new AuthException(
                410,
                "KAKAO_SIGNUP_EXPIRED",
                "카카오 가입 증표가 만료되었거나 이미 사용되었습니다.");
    }
}
