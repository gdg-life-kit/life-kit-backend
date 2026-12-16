package com.lifekit.backend.auth.service;

import com.lifekit.backend.auth.dto.*;
import com.lifekit.backend.auth.entity.PhoneVerification;
import com.lifekit.backend.auth.repository.PhoneVerificationRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.*;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

@Service
public class PhoneVerificationService {

    private static final int MAX_ATTEMPTS = 5;
    private static final int MAX_SEND_COUNT = 5;

    private final PhoneVerificationRepository repository;
    private final Environment environment;
    private final String otpSecret;

    private final SecureRandom random = new SecureRandom();

    public PhoneVerificationService(
            PhoneVerificationRepository repository,
            Environment environment,
            @Value("${AUTH_OTP_SECRET:}") String otpSecret) {

        this.repository = repository;
        this.environment = environment;
        this.otpSecret = otpSecret;
    }

    @Transactional
    public ChallengeResponse sendCode(ChallengeRequest request) {

        // 실제 문자 발송 연동 전에는 로컬 환경만 허용
        if (!environment.matchesProfiles("local")) {
            throw new AuthException(
                    500, "INTERNAL_ERROR",
                    "문자 발송 서비스가 준비되지 않았습니다."
            );
        }

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime expiresAt = now.plusMinutes(3);

        String challengeId = "ch_" + UUID.randomUUID();
        String code = String.format(
                Locale.ROOT, "%06d", random.nextInt(1000000)
        );

        String codeHash = hash(
                "otp:" + challengeId + ":" + code
        );

        PhoneVerification verification = repository
                .findByPhoneNumberAndPurpose(
                        request.phone(),
                        request.purpose()
                )
                .orElse(null);

        if (verification == null) {
            verification = new PhoneVerification(
                    challengeId,
                    request.phone(),
                    request.purpose(),
                    codeHash,
                    now,
                    expiresAt
            );
        } else {

            LocalDateTime lastSentAt =
                    verification.getExpiresAt().minusMinutes(3);

            if (now.isBefore(lastSentAt.plusSeconds(60))) {
                throw new AuthException(
                        429, "TOO_MANY_REQUESTS",
                        "60초 후 다시 요청해 주세요."
                );
            }

            boolean withinHour = now.isBefore(
                    verification.getSendWindowStartedAt()
                            .plusHours(1)
            );

            if (withinHour &&
                    verification.getSendCount() >= MAX_SEND_COUNT) {

                throw new AuthException(
                        429, "TOO_MANY_REQUESTS",
                        "인증번호 요청 횟수를 초과했습니다."
                );
            }

            verification.resend(
                    challengeId, codeHash, now, expiresAt
            );
        }

        repository.saveAndFlush(verification);

        // 로컬 테스트 전용 모의 문자 발송
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        System.out.println(
                                "[LOCAL SMS] 인증번호: " + code
                        );
                    }
                }
        );

        return new ChallengeResponse(
                challengeId, toKoreaTime(expiresAt)
        );
    }

    @Transactional(noRollbackFor = AuthException.class)
    public ProofResponse verifyCode(VerifyRequest request) {

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);

        PhoneVerification verification = repository
                .findByChallengeId(request.challengeId())
                .orElseThrow(() -> new AuthException(
                        400, "INVALID_VERIFICATION_CODE",
                        "유효하지 않은 인증번호입니다."
                ));

        if (!now.isBefore(verification.getExpiresAt()) ||
                verification.getVerifiedAt() != null) {

            throw new AuthException(
                    400, "INVALID_VERIFICATION_CODE",
                    "만료되었거나 이미 인증된 요청입니다."
            );
        }

        if (verification.getAttemptCount() >= MAX_ATTEMPTS) {
            throw new AuthException(
                    429, "TOO_MANY_REQUESTS",
                    "인증 시도 횟수를 초과했습니다."
            );
        }

        String inputHash = hash(
                "otp:" + request.challengeId() + ":" + request.code()
        );

        if (!MessageDigest.isEqual(
                verification.getCodeHash()
                        .getBytes(StandardCharsets.UTF_8),
                inputHash.getBytes(StandardCharsets.UTF_8))) {

            verification.increaseAttemptCount(now);

            if (verification.getAttemptCount() >= MAX_ATTEMPTS) {
                throw new AuthException(
                        429, "TOO_MANY_REQUESTS",
                        "인증 시도 횟수를 초과했습니다."
                );
            }

            throw new AuthException(
                    400, "INVALID_VERIFICATION_CODE",
                    "인증번호가 일치하지 않습니다."
            );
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
                now
        );

        return new ProofResponse(
                proofToken,
                toKoreaTime(proofExpiresAt)
        );
    }

    private String hash(String value) {
        if (otpSecret.length() < 32) {
            throw new AuthException(
                    500, "INTERNAL_ERROR",
                    "인증 서비스 설정을 확인해 주세요."
            );
        }

        try {
            Mac mac = Mac.getInstance("HmacSHA256");

            mac.init(new SecretKeySpec(
                    otpSecret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"
            ));

            return HexFormat.of().formatHex(
                    mac.doFinal(
                            value.getBytes(StandardCharsets.UTF_8)
                    )
            );

        } catch (Exception e) {
            throw new IllegalStateException(
                    "인증 해시 생성 실패", e
            );
        }
    }

    private OffsetDateTime toKoreaTime(LocalDateTime dateTime) {
        return dateTime.atOffset(ZoneOffset.UTC)
                .withOffsetSameInstant(ZoneOffset.ofHours(9));
    }
}
