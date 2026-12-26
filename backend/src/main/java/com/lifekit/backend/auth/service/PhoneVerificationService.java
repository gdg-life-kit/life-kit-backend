
package com.lifekit.backend.auth.service;

import com.lifekit.backend.auth.dto.ChallengeRequest;
import com.lifekit.backend.auth.dto.ChallengeResponse;
import com.lifekit.backend.auth.dto.ProofResponse;
import com.lifekit.backend.auth.dto.VerifyRequest;
import com.lifekit.backend.auth.entity.PhoneVerification;
import com.lifekit.backend.auth.entity.VerificationPurpose;
import com.lifekit.backend.auth.repository.PhoneVerificationRepository;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class PhoneVerificationService {

    private static final int MAX_ATTEMPTS = 5;
    private static final int MAX_SEND_COUNT = 5;
    private static final Duration CODE_LIFETIME = Duration.ofMinutes(3);
    private static final Duration RESEND_INTERVAL = Duration.ofSeconds(60);

    private final PhoneVerificationRepository repository;
    private final Environment environment;
    private final VerificationSmsSender smsSender;
    private final Clock clock;
    private final String otpSecret;
    private final SecureRandom random = new SecureRandom();

    public PhoneVerificationService(
            PhoneVerificationRepository repository,
            Environment environment,
            VerificationSmsSender smsSender,
            @Value("${AUTH_OTP_SECRET:}") String otpSecret,
            @Qualifier("verificationClock") Clock clock) {

        this.repository = repository;
        this.environment = environment;
        this.smsSender = smsSender;
        this.otpSecret = otpSecret;
        this.clock = clock;
    }

    @Transactional
    public ChallengeResponse sendCode(ChallengeRequest request) {

        return sendBoundCode(request, null, null);
    }

    @Transactional
    public ChallengeResponse sendBoundCode(ChallengeRequest request, Long userId, Long delegationId) {
        boolean validBinding = switch (request.purpose()) {
            case DELEGATION_CONFIRM -> userId != null && delegationId != null;
            case PHONE_CHANGE -> userId != null && delegationId == null;
            case PASSWORD_RESET, KAKAO_LINK -> delegationId == null;
            default -> userId == null && delegationId == null;
        };
        if (!validBinding) {
            throw new AuthException(400, "INVALID_INPUT", "연결 요청을 지정해 주세요.");
        }
        requireVerificationSender();

        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime expiresAt = now.plus(CODE_LIFETIME);

        String challengeId = "ch_" + UUID.randomUUID();

        String code = generateCode(request.phone());

        String codeHash = hash("otp:" + challengeId + ":" + code);

        PhoneVerification verification = repository
                .findByPhoneNumberAndPurpose(request.phone(), request.purpose())
                .orElse(null);

        if (verification == null) {
            verification = new PhoneVerification(
                    challengeId,
                    request.phone(),
                    request.purpose(),
                    codeHash,
                    now,
                    expiresAt);
        } else {
            LocalDateTime retryAt = nextAllowedAt(verification);
            if (now.isBefore(retryAt)) {
                long seconds = remainingSeconds(now, retryAt);
                throw new AuthException(429, "TOO_MANY_REQUESTS",
                        seconds + "초 후 다시 요청해 주세요.", seconds);
            }

            verification.resend(challengeId, codeHash, now, expiresAt);
        }

        // 재전송 시 이전 연결의 증표와 귀속 정보를 함께 교체한다.
        verification.bind(userId, delegationId);
        repository.saveAndFlush(verification);

        // 커밋 이후 발송이 실패해도 요청 횟수와 재전송 제한은 이미 저장됐다.
        LocalDateTime nextRequest = nextAllowedAt(verification);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        // 미가입 번호도 같은 응답과 재요청 제한을 적용하되 문자는 보내지 않는다.
                        if (userId == null && (request.purpose() == VerificationPurpose.PASSWORD_RESET
                                || request.purpose() == VerificationPurpose.KAKAO_LINK)) return;
                        try {
                            smsSender.sendCode(request.phone(), code);
                        } catch (AuthException e) {
                            if (e.getStatus() != 503 || !"SMS_UNAVAILABLE".equals(e.getCode())) {
                                throw e;
                            }
                            throw new AuthException(e.getStatus(), e.getCode(), e.getMessage(),
                                    remainingSeconds(LocalDateTime.now(clock), nextRequest));
                        }
                    }
                });

        return new ChallengeResponse(
                challengeId, toKoreaTime(expiresAt));
    }

    @Transactional(noRollbackFor = AuthException.class)
    public ProofResponse verifyCode(VerifyRequest request) {

        requireVerificationSender();

        if (isLocalTestEnabled()) {
            validateLocalTestConfiguration();
        }

        LocalDateTime now = LocalDateTime.now(clock);

        PhoneVerification verification = repository
                .findByChallengeId(request.challengeId())
                .orElseThrow(() -> new AuthException(
                        400,
                        "INVALID_VERIFICATION_CODE",
                        "유효하지 않은 인증번호입니다."));

        if (!now.isBefore(verification.getExpiresAt())
                || verification.getVerifiedAt() != null
                || verification.getCodeHash() == null) {

            throw new AuthException(
                    400,
                    "INVALID_VERIFICATION_CODE",
                    "만료되었거나 이미 인증된 요청입니다.");
        }

        if (verification.getAttemptCount() >= MAX_ATTEMPTS) {
            throw new AuthException(
                    429,
                    "TOO_MANY_REQUESTS",
                    "인증 시도 횟수를 초과했습니다.");
        }

        String inputHash = hash(
                "otp:" + request.challengeId() + ":" + request.code());

        if (!MessageDigest.isEqual(
                verification.getCodeHash().getBytes(StandardCharsets.UTF_8),
                inputHash.getBytes(StandardCharsets.UTF_8))) {

            verification.increaseAttemptCount(now);

            if (verification.getAttemptCount() >= MAX_ATTEMPTS) {
                throw new AuthException(
                        429,
                        "TOO_MANY_REQUESTS",
                        "인증 시도 횟수를 초과했습니다.");
            }

            throw new AuthException(
                    400,
                    "INVALID_VERIFICATION_CODE",
                    "인증번호가 일치하지 않습니다.");
        }

        byte[] tokenBytes = new byte[32];
        random.nextBytes(tokenBytes);

        String proofToken = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(tokenBytes);

        LocalDateTime proofExpiresAt = now.plusMinutes(5);

        verification.verify(
                hash("proof:" + proofToken),
                proofExpiresAt,
                now);

        return new ProofResponse(
                proofToken, toKoreaTime(proofExpiresAt));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PhoneVerification consumeSignupProof(String proofToken) {
        return consumeProof(proofToken, VerificationPurpose.SIGNUP);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PhoneVerification consumeDelegateProof(String proofToken) {
        return consumeProof(proofToken, VerificationPurpose.DELEGATE_AUTH);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PhoneVerification consumeConfirmation(String token) {
        return consumeProof(token, VerificationPurpose.DELEGATION_CONFIRM);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String resetPhone(String token) {
        // 잠금 순서를 회원 → 인증 증표로 통일한다. 증표 자체는 회원 잠금 후 다시 검증한다.
        return repository.findPhoneForProof(hash("proof:" + token))
                .orElseThrow(() -> new AuthException(400, "INVALID_PROOF", "사용할 수 없는 인증 증표입니다."));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PhoneVerification consumeKakaoLinkProof(String token) {
        return consumeProof(token, VerificationPurpose.KAKAO_LINK);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PhoneVerification consumeResetProof(String token) {
        return consumeProof(token, VerificationPurpose.PASSWORD_RESET);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PhoneVerification consumePhoneChangeProof(String token) {
        return consumeProof(token, VerificationPurpose.PHONE_CHANGE);
    }

    private PhoneVerification consumeProof(String proofToken, VerificationPurpose purpose) {

        PhoneVerification verification = repository
                .findByProofTokenHash(hash("proof:" + proofToken))
                .orElseThrow(() -> new AuthException(
                        400,
                        "INVALID_PROOF",
                        "유효하지 않은 인증 증표입니다."));

        LocalDateTime now = LocalDateTime.now(clock);

        if (verification.getVerifiedAt() == null
                || verification.getConsumedAt() != null
                || verification.getProofExpiresAt() == null
                || !now.isBefore(verification.getProofExpiresAt())
                || verification.getPurpose() != purpose) {

            throw new AuthException(
                    400,
                    "INVALID_PROOF",
                    "사용할 수 없는 인증 증표입니다.");
        }

        verification.consume(now);

        return verification;
    }

    private static LocalDateTime nextAllowedAt(PhoneVerification verification) {
        // 마지막 요청 후 60초와 시간당 한도가 겹치면 더 늦은 시각을 적용한다.
        LocalDateTime cooldown = verification.getExpiresAt().minus(CODE_LIFETIME).plus(RESEND_INTERVAL);
        LocalDateTime windowEnd = verification.getSendWindowStartedAt().plusHours(1);
        return verification.getSendCount() >= MAX_SEND_COUNT && windowEnd.isAfter(cooldown)
                ? windowEnd : cooldown;
    }

    private static long remainingSeconds(LocalDateTime now, LocalDateTime retryAt) {
        Duration remaining = Duration.between(now, retryAt);
        return Math.max(0, remaining.getSeconds() + (remaining.getNano() == 0 ? 0 : 1));
    }

    private void requireVerificationSender() {
        if (!environment.matchesProfiles("local") && !(smsSender instanceof VerificationSmsSender.Live)) {
            throw new AuthException(
                    500,
                    "INTERNAL_ERROR",
                    "문자 인증 서비스가 준비되지 않았습니다.");
        }
    }

    private boolean isLocalTestEnabled() {
        return Boolean.TRUE.equals(
                environment.getProperty(
                        "AUTH_LOCAL_TEST_ENABLED", Boolean.class, false));
    }

    private String generateCode(String phone) {
        if (!isLocalTestEnabled()) {
            return String.format(
                    Locale.ROOT, "%06d", random.nextInt(1000000));
        }

        validateLocalTestConfiguration();

        String testPhone =
                environment.getProperty("AUTH_LOCAL_TEST_PHONE", "");

        if (!testPhone.equals(phone)) {
            throw new AuthException(
                    400,
                    "INVALID_INPUT",
                    "지정된 로컬 테스트 번호만 사용할 수 있습니다.");
        }

        return environment.getProperty("AUTH_LOCAL_TEST_CODE", "");
    }

    private void validateLocalTestConfiguration() {
        boolean localOnly = Arrays.equals(
                environment.getActiveProfiles(),
                new String[] {"local"});

        String serverAddress =
                environment.getProperty("server.address", "");

        String testPhone =
                environment.getProperty("AUTH_LOCAL_TEST_PHONE", "");

        String testCode =
                environment.getProperty("AUTH_LOCAL_TEST_CODE", "");

        if (!localOnly
                || !"127.0.0.1".equals(serverAddress)
                || !testPhone.matches("^010[0-9]{8}$")
                || !testCode.matches("^[0-9]{6}$")) {

            throw new AuthException(
                    500,
                    "INTERNAL_ERROR",
                    "로컬 인증 테스트 설정을 확인해 주세요.");
        }
    }

    private String hash(String value) {
        if (otpSecret.length() < 32) {
            throw new AuthException(
                    500,
                    "INTERNAL_ERROR",
                    "인증 서비스 설정을 확인해 주세요.");
        }

        try {
            Mac mac = Mac.getInstance("HmacSHA256");

            mac.init(new SecretKeySpec(
                    otpSecret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"));

            return HexFormat.of().formatHex(
                    mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));

        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("인증 해시 생성 실패", e);
        }
    }

    private OffsetDateTime toKoreaTime(LocalDateTime dateTime) {
        return dateTime.atOffset(ZoneOffset.UTC)
                .withOffsetSameInstant(ZoneOffset.ofHours(9));
    }
}
