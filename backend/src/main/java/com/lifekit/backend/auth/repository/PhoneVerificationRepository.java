package com.lifekit.backend.auth.repository;

import com.lifekit.backend.auth.entity.PhoneVerification;
import com.lifekit.backend.auth.entity.VerificationPurpose;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface PhoneVerificationRepository
        extends JpaRepository<PhoneVerification, Long> {

    // AUTH-02 locks the same row. Keep expires_at and the send window for resend limits.
    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE phone_verifications
               SET code_hash = NULL, proof_token_hash = NULL, proof_expires_at = NULL,
                   updated_at = UTC_TIMESTAMP(6)
             WHERE bound_delegation_id = ?1 AND bound_user_id = ?2
               AND purpose = 'DELEGATION_CONFIRM' AND consumed_at IS NULL
               AND (code_hash IS NOT NULL OR proof_token_hash IS NOT NULL)
            """, nativeQuery = true)
    int invalidateUnusedConfirmation(Long delegationId, Long recipientId);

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
