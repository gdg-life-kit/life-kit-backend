package com.lifekit.backend.auth.kakao.service;

import com.lifekit.backend.auth.dto.LoginResponse;
import com.lifekit.backend.auth.dto.ProfileResponse;
import com.lifekit.backend.auth.kakao.dto.KakaoPendingResponse;
import com.lifekit.backend.auth.kakao.entity.KakaoAccount;
import com.lifekit.backend.auth.kakao.entity.KakaoSignupToken;
import com.lifekit.backend.auth.kakao.repository.KakaoAccountRepository;
import com.lifekit.backend.auth.kakao.repository.KakaoSignupTokenRepository;
import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.auth.service.JwtTokenService;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.entity.UserStatus;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KakaoMemberService {

    private static final long SIGNUP_EXPIRATION_MINUTES = 10;

    private final KakaoAccountRepository accountRepository;
    private final KakaoSignupTokenRepository signupTokenRepository;
    private final JwtTokenService jwtTokenService;

    public KakaoMemberService(
            KakaoAccountRepository accountRepository,
            KakaoSignupTokenRepository signupTokenRepository,
            JwtTokenService jwtTokenService) {

        this.accountRepository = accountRepository;
        this.signupTokenRepository = signupTokenRepository;
        this.jwtTokenService = jwtTokenService;
    }

    @Transactional
    public ExchangeResult findOrPrepare(Long kakaoUserId) {
        KakaoAccount account = accountRepository
                .findByKakaoUserId(kakaoUserId)
                .orElse(null);

        if (account != null) {
            return new ExchangeResult(
                    issueSession(account.getUser()), null);
        }

        String signupToken = KakaoTokenUtil.randomToken();

        LocalDateTime now = KakaoTokenUtil.now();
        LocalDateTime expiresAt =
                now.plusMinutes(SIGNUP_EXPIRATION_MINUTES);

        KakaoSignupToken token = new KakaoSignupToken(
                KakaoTokenUtil.hash(signupToken),
                kakaoUserId,
                now,
                expiresAt);

        signupTokenRepository.saveAndFlush(token);

        return new ExchangeResult(
                null,
                new KakaoPendingResponse(
                        signupToken,
                        KakaoTokenUtil.toKoreaTime(expiresAt)));
    }

    public LoginResponse issueSession(User user) {
        if (user.getStatus() != UserStatus.ACTIVE
                || user.getAccountType() != AccountType.GENERAL) {

            throw new AuthException(
                    401,
                    "KAKAO_CODE_INVALID",
                    "카카오 로그인을 완료할 수 없습니다.");
        }

        Jwt jwt = jwtTokenService.issue(user.getPublicId());

        ProfileResponse profile = new ProfileResponse(
                user.getPublicId(),
                user.getName(),
                maskPhone(user.getPhoneNumber()),
                user.getAccountType());

        return new LoginResponse(
                jwt.getTokenValue(),
                jwt.getExpiresAt().atOffset(ZoneOffset.ofHours(9)),
                profile);
    }

    private String maskPhone(String phone) {
        return phone.substring(0, 3)
                + "-****-"
                + phone.substring(phone.length() - 4);
    }

    public record ExchangeResult(
            LoginResponse session,
            KakaoPendingResponse pending) {}
}
