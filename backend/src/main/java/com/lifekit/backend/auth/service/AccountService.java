package com.lifekit.backend.auth.service;

import com.lifekit.backend.auth.dto.ChallengeRequest;
import com.lifekit.backend.auth.dto.ChallengeResponse;
import com.lifekit.backend.auth.entity.VerificationPurpose;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@RequiredArgsConstructor
public class AccountService {
    private final UserRepository users;
    private final PhoneVerificationService verification;
    private final PasswordEncoder passwords;
    private final LoginRateLimiter attempts;
    private final JdbcTemplate jdbc;
    private final AccountWithdrawal withdrawal;

    // 발급 중인 세션도 변경 직전의 회원 버전을 사용한다. 같은 마이크로초의 변경도 구분한다.
    private static final String VERSION =
            "updated_at=GREATEST(UTC_TIMESTAMP(6),TIMESTAMPADD(MICROSECOND,1,updated_at)) WHERE id=?";

    public ChallengeResponse challenge(ChallengeRequest request, Jwt jwt) {
        if (request.delegationId() != null) {
            throw new AuthException(400, "INVALID_INPUT", "연결 번호를 제외해 주세요.");
        }
        if (request.purpose() == VerificationPurpose.KAKAO_LINK
                || request.purpose() == VerificationPurpose.PASSWORD_RESET) {
            Long id = users.lockByPhone(request.phone()).filter(this::eligible).map(User::getId).orElse(null);
            return verification.sendBoundCode(request, id, null);
        }
        User user = member(jwt);
        return verification.sendBoundCode(request, user.getId(), null);
    }

    public void reset(String token, String password) {
        String phone = verification.resetPhone(token);
        User user = users.lockByPhone(phone).filter(this::eligible).orElseThrow(this::invalidProof);
        var proof = verification.consumeResetProof(token);
        if (!phone.equals(proof.getPhoneNumber()) || !user.getId().equals(proof.getBoundUserId())) {
            throw invalidProof();
        }
        replacePassword(user, password);
    }

    public void changePassword(Jwt jwt, String current, String password) {
        replacePassword(reauthenticate(jwt, current), password);
    }

    private void replacePassword(User user, String password) {
        if (passwords.matches(password, user.getPasswordHash())) {
            throw new AuthException(400, "PASSWORD_REUSED", "기존과 다른 비밀번호를 입력해 주세요.");
        }
        jdbc.update("UPDATE users SET password_hash=?, " + VERSION, passwords.encode(password), user.getId());
        invalidateProofs(user);
    }

    public void rename(Jwt jwt, String current, String name) {
        User user = reauthenticate(jwt, current);
        jdbc.update("UPDATE users SET name=?, " + VERSION, name, user.getId());
    }

    public void changePhone(Jwt jwt, String current, String token) {
        User user = reauthenticate(jwt, current);
        var proof = verification.consumePhoneChangeProof(token);
        if (!user.getId().equals(proof.getBoundUserId())) throw invalidProof();
        String phone = proof.getPhoneNumber();
        if (phone.equals(user.getPhoneNumber())) throw phoneConflict();
        try {
            jdbc.update("UPDATE users SET phone_number=?, phone_verified_at=UTC_TIMESTAMP(6), " + VERSION,
                    phone, user.getId());
        } catch (DuplicateKeyException conflict) {
            throw phoneConflict();
        }
        invalidateProofs(user);
    }

    private void invalidateProofs(User user) {
        // 기존 번호 및 회원에게 발급된 인증번호와 미사용 증표를 모두 만료한다. 발송 제한은 유지한다.
        users.flush();
        jdbc.update("""
                UPDATE phone_verifications SET proof_token_hash=NULL, code_hash=NULL, consumed_at=UTC_TIMESTAMP(6)
                WHERE bound_user_id=? OR phone_number=?
                """, user.getId(), user.getPhoneNumber());
    }

    public void withdraw(Jwt jwt, String current) {
        withdrawal.remove(reauthenticate(jwt, current));
    }

    // 회원 잠금 후 증표의 목적과 발급 당시 회원을 함께 확인해 번호 재사용에 따른 오연결을 막는다.
    @Transactional(propagation = Propagation.MANDATORY)
    public User verifyKakaoLink(String token, String password) {
        String phone = verification.resetPhone(token);
        User user = users.lockByPhone(phone).filter(this::eligible).orElseThrow(this::invalidProof);
        var proof = verification.consumeKakaoLinkProof(token);
        if (!phone.equals(proof.getPhoneNumber()) || !user.getId().equals(proof.getBoundUserId())) {
            throw invalidProof();
        }
        return checkPassword(user, password);
    }

    private User reauthenticate(Jwt jwt, String password) {
        return checkPassword(member(jwt), password);
    }

    private User checkPassword(User user, String password) {
        attempts.check("account:" + user.getPublicId());
        if (!passwords.matches(password, user.getPasswordHash())) {
            throw new AuthException(403, "INVALID_PASSWORD", "현재 비밀번호를 확인해 주세요.");
        }
        return user;
    }

    private User member(Jwt jwt) {
        if (jwt == null) throw unauthorized();
        User user = users.lockByPublicId(jwt.getSubject())
                .filter(u -> u.getStatus() == UserStatus.ACTIVE)
                .filter(u -> u.sessionVersion().equals(jwt.getClaimAsString("memberVersion")))
                .orElseThrow(this::unauthorized);
        if (!eligible(user)) {
            throw new AuthException(403, "PASSWORD_ACCOUNT_REQUIRED", "비밀번호가 있는 일반 회원만 이용할 수 있습니다.");
        }
        return user;
    }

    private boolean eligible(User user) {
        return user.getStatus() == UserStatus.ACTIVE && user.getAccountType() == AccountType.GENERAL
                && user.getPasswordHash() != null && !user.getPasswordHash().isBlank();
    }

    private AuthException unauthorized() {
        return new AuthException(401, "AUTH_REQUIRED", "다시 로그인해 주세요.");
    }

    private AuthException invalidProof() {
        return new AuthException(400, "INVALID_PROOF", "사용할 수 없는 인증 증표입니다.");
    }

    private AuthException phoneConflict() {
        return new AuthException(409, "PHONE_UNAVAILABLE", "사용할 수 없는 번호입니다.");
    }
}
