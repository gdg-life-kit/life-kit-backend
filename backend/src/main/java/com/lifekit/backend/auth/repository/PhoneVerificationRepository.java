package com.lifekit.backend.auth.repository;

import com.lifekit.backend.auth.entity.PhoneVerification;
import com.lifekit.backend.auth.entity.VerificationPurpose;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.Optional;

public interface PhoneVerificationRepository
        extends JpaRepository<PhoneVerification, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PhoneVerification> findByChallengeId(
            String challengeId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PhoneVerification> findByPhoneNumberAndPurpose(
            String phoneNumber,
            VerificationPurpose purpose
    );

    @org.springframework.data.jpa.repository.Query(
            "select v.phoneNumber from PhoneVerification v where v.proofTokenHash = :hash")
    Optional<String> findPhoneForProof(String hash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PhoneVerification> findByProofTokenHash(
            String proofTokenHash
    );
}
