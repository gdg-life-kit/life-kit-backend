package com.lifekit.backend.delegation.service;

import com.lifekit.backend.auth.dto.ChallengeRequest;
import com.lifekit.backend.auth.dto.ChallengeResponse;
import com.lifekit.backend.auth.entity.VerificationPurpose;
import com.lifekit.backend.auth.repository.PhoneVerificationRepository;
import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.auth.service.PhoneVerificationService;
import com.lifekit.backend.delegation.dto.DelegationDecisionRequest;
import com.lifekit.backend.delegation.dto.DelegationInviteRequest;
import com.lifekit.backend.delegation.dto.DelegationListResponse;
import com.lifekit.backend.delegation.dto.DelegationResponse;
import com.lifekit.backend.delegation.entity.Delegation;
import com.lifekit.backend.delegation.entity.DelegationStatus;
import com.lifekit.backend.delegation.event.DelegationChangedEvent;
import com.lifekit.backend.delegation.repository.DelegationRepository;
import com.lifekit.backend.notification.event.NotificationEvent;
import com.lifekit.backend.user.entity.AccountType;
import com.lifekit.backend.user.entity.User;
import com.lifekit.backend.user.entity.UserStatus;
import com.lifekit.backend.user.repository.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DelegationService {

    private final DelegationRepository delegationRepository;
    private final UserRepository userRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final DelegationInviteRateLimiter rateLimiter;

    private final PhoneVerificationService proofs;
    private final PhoneVerificationRepository verifications;
    private final Clock clock;
    private final Duration preAuthTtl;

    public DelegationService(
            DelegationRepository delegationRepository,
            UserRepository userRepository,
            ApplicationEventPublisher eventPublisher,
            DelegationInviteRateLimiter rateLimiter,
            PhoneVerificationService proofs,
            PhoneVerificationRepository verifications,
            @Qualifier("verificationClock") Clock clock,
            @Value("${LIFE_KIT_DELEGATE_PREAUTH_MINUTES:10}") long minutes) {
        if (minutes < 0) throw new IllegalArgumentException("Negative pre-auth lifetime");
        this.preAuthTtl = Duration.ofMinutes(minutes);
        this.clock = clock;
        this.proofs = proofs;
        this.verifications = verifications;
        this.delegationRepository = delegationRepository;
        this.userRepository = userRepository;
        this.eventPublisher = eventPublisher;
        this.rateLimiter = rateLimiter;
    }

    @Transactional
    public DelegationResponse invite(
            String userId, DelegationInviteRequest request) {

        User owner = getActiveMember(userId);

        if (owner.getAccountType() != AccountType.GENERAL) {
            throw new AuthException(
                    403, "FORBIDDEN", "일반 회원만 대리인을 지정할 수 있습니다.");
        }

        rateLimiter.check(owner.getId());

        if (owner.getPhoneNumber().equals(request.phone())) {
            throw new AuthException(
                    400, "SELF_INVITE", "본인을 대리인으로 지정할 수 없습니다.");
        }

        if (delegationRepository.existsByOwnerIdAndStatusIn(
                owner.getId(),
                List.of(DelegationStatus.PENDING, DelegationStatus.PENDING_VERIFICATION, DelegationStatus.ACTIVE))) {
            throw delegationExists();
        }

        User delegate = userRepository.findByPhoneNumber(request.phone())
                .filter(user -> user.getStatus() == UserStatus.ACTIVE)
                .filter(user -> user.getPhoneVerifiedAt() != null)
                .orElseThrow(() -> new AuthException(
                        404, "DELEGATE_NOT_FOUND", "연결할 계정을 찾을 수 없습니다."));

        Delegation delegation = new Delegation(
                owner,
                delegate,
                request.name().strip(),
                request.relationship());

        try {
            delegationRepository.saveAndFlush(delegation);
        } catch (DataIntegrityViolationException exception) {
            if (isActiveOwnerViolation(exception)) {
                throw delegationExists();
            }
            throw exception;
        }

        publishEvent(delegation, owner.getId());

        return toResponse(delegation, owner);
    }

    @Transactional(readOnly = true)
    public DelegationListResponse getDelegations(String userId) {

        User member = getActiveMember(userId);

        List<DelegationResponse> items = delegationRepository
                .findAllByOwnerIdOrDelegateIdOrderByIdDesc(
                        member.getId(), member.getId())
                .stream()
                .map(delegation -> toResponse(delegation, member))
                .toList();

        return new DelegationListResponse(items);
    }

    @Transactional(readOnly = true)
    public DelegationResponse getDelegation(
            String userId, String delegationId) {

        User member = getActiveMember(userId);

        Delegation delegation =
                findParticipantDelegation(member, delegationId, false);

        return toResponse(delegation, member);
    }

    @Transactional
    public DelegationResponse answer(
            String userId,
            String delegationId,
            DelegationDecisionRequest request) {

        User member = getActiveMember(userId);

        Delegation delegation =
                findParticipantDelegation(member, delegationId, true);

        if (!delegation.getDelegate().getId().equals(member.getId())) {
            throw new AuthException(
                    403, "FORBIDDEN", "초대받은 회원만 응답할 수 있습니다.");
        }

        boolean accepting = request.decision() == DelegationDecisionRequest.Decision.ACCEPT;
        DelegationStatus current = delegation.getStatus();
        if ((accepting && (current == DelegationStatus.ACTIVE
                || current == DelegationStatus.PENDING_VERIFICATION))
                || (!accepting && current == DelegationStatus.REJECTED)) {
            return toResponse(delegation, member);
        }

        if (delegation.getStatus() != DelegationStatus.PENDING) {
            throw new AuthException(
                    409, "DELEGATION_DECIDED", "이미 처리한 연결 요청입니다.");
        }

        if (accepting) {
            if (delegation.getOwner().getStatus() != UserStatus.ACTIVE) {
                throw new AuthException(
                        403, "FORBIDDEN", "현재 수락할 수 없는 연결 요청입니다.");
            }

            if (hasRecentDelegateAuth(member)) {
                delegation.accept();
            } else {
                delegation.awaitVerification();
            }
        } else {
            delegation.reject();
        }

        publishEvent(delegation, member.getId());

        return toResponse(delegation, member);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void revoke(String userId, String delegationId) {

        User member = getActiveMember(userId);

        Delegation delegation =
                findParticipantDelegation(member, delegationId, true);

        if (delegation.getStatus() == DelegationStatus.REVOKED
                || delegation.getStatus() == DelegationStatus.REJECTED) {
            return;
        }

        // Lock order matches DEL-06: delegation first, verification second.
        verifications.invalidateUnusedConfirmation(
                delegation.getId(), delegation.getDelegate().getId());
        delegation.revoke();

        publishEvent(delegation, member.getId());
    }

    private boolean hasRecentDelegateAuth(User member) {
        var recent = verifications.findByPhoneNumberAndPurpose(
                member.getPhoneNumber(), VerificationPurpose.DELEGATE_AUTH);
        LocalDateTime now = LocalDateTime.now(clock);
        return recent.filter(v -> member.getId().equals(v.getBoundUserId())
                && member.getPhoneNumber().equals(v.getPhoneNumber())
                && v.getVerifiedAt() != null && v.getConsumedAt() != null
                && !v.getConsumedAt().isBefore(v.getVerifiedAt())
                && !v.getConsumedAt().isAfter(now)
                && v.getVerifiedAt().isAfter(now.minus(preAuthTtl))).isPresent();
    }

    private Delegation pending(User member, String id, String conflictCode) {
        Delegation d = findParticipantDelegation(member, id, true);
        if (!member.getId().equals(d.getDelegate().getId())
                || d.getOwner().getStatus() != UserStatus.ACTIVE) {
            throw new AuthException(403, "FORBIDDEN", "수신자만 인증할 수 있습니다.");
        }
        if (d.getStatus() != DelegationStatus.PENDING_VERIFICATION) {
            throw new AuthException(409, conflictCode, "인증 대기 상태가 아닙니다.");
        }
        return d;
    }

    @Transactional
    public ChallengeResponse challenge(String subject, ChallengeRequest request) {
        User member = getActiveMember(subject);
        Delegation d = pending(member, request.delegationId(), "DELEGATION_DECIDED");
        if (!member.getPhoneNumber().equals(request.phone())) {
            throw new AuthException(403, "FORBIDDEN", "등록된 번호를 확인해 주세요.");
        }
        return proofs.sendBoundCode(request, member.getId(), d.getId());
    }

    @Transactional
    public DelegationResponse confirm(String subject, String id, String token) {
        User member = getActiveMember(subject);
        Delegation d = pending(member, id, "DELEGATION_NOT_VERIFYING");
        try {
            var proof = proofs.consumeConfirmation(token);
            if (!d.getId().equals(proof.getBoundDelegationId())
                    || !member.getId().equals(proof.getBoundUserId())
                    || !member.getPhoneNumber().equals(proof.getPhoneNumber())) {
                throw invalidProof();
            }
        } catch (AuthException e) {
            if ("INVALID_PROOF".equals(e.getCode())) throw invalidProof();
            throw e;
        }
        d.confirm();
        publishEvent(d, member.getId());
        return toResponse(d, member);
    }

    private AuthException invalidProof() {
        return new AuthException(400, "INVALID_DELEGATION_PROOF", "유효하지 않은 연결 인증 증표입니다.");
    }

    private User getActiveMember(String userId) {

        return userRepository.findByPublicId(userId)
                .filter(user -> user.getStatus() == UserStatus.ACTIVE)
                .orElseThrow(() -> new AuthException(
                        401, "AUTH_REQUIRED", "로그인 정보가 유효하지 않습니다."));
    }

    private Delegation findParticipantDelegation(
            User member, String delegationId, boolean forUpdate) {

        if (delegationId == null
                || !delegationId.matches("^[A-Za-z0-9_-]{1,64}$")) {
            throw new AuthException(
                    400, "INVALID_INPUT", "연결 ID를 확인해 주세요.");
        }

        Optional<Delegation> result = forUpdate
                ? delegationRepository.findByPublicId(delegationId)
                : delegationRepository.findOneByPublicId(delegationId);

        Delegation delegation = result.orElseThrow(() -> new AuthException(
                404, "NOT_FOUND", "대상을 찾을 수 없습니다."));

        boolean isOwner = delegation.getOwner().getId().equals(member.getId());
        boolean isDelegate = delegation.getDelegate().getId().equals(member.getId());

        if (!isOwner && !isDelegate) {
            throw new AuthException(
                    404, "NOT_FOUND", "대상을 찾을 수 없습니다.");
        }

        return delegation;
    }

    private DelegationResponse toResponse(
            Delegation delegation, User member) {

        String direction = delegation.getOwner().getId().equals(member.getId())
                ? "SENT"
                : "RECEIVED";

        return new DelegationResponse(
                delegation.getPublicId(),
                delegation.getOwner().getName(),
                delegation.getDelegateName(),
                direction,
                delegation.getStatus(),
                delegation.getRelationship(),
                toKoreaTime(delegation.getCreatedAt()),
                toKoreaTime(delegation.getRespondedAt()));
    }

    private OffsetDateTime toKoreaTime(LocalDateTime dateTime) {

        if (dateTime == null) {
            return null;
        }

        return dateTime.atOffset(ZoneOffset.UTC)
                .withOffsetSameInstant(ZoneOffset.ofHours(9));
    }

    private void publishEvent(Delegation delegation, Long actorId) {

        // 동기 알림 처리기가 DB에서 전환된 상태를 조회한다.
        delegationRepository.flush();
        switch (delegation.getStatus()) {
            case PENDING -> eventPublisher.publishEvent(new NotificationEvent.DelegationInvited(delegation.getId()));
            case ACTIVE -> eventPublisher.publishEvent(new NotificationEvent.DelegationAccepted(delegation.getId()));
            case REJECTED -> eventPublisher.publishEvent(new NotificationEvent.DelegationRejected(delegation.getId()));
            default -> { }
        }
        eventPublisher.publishEvent(new DelegationChangedEvent(
                delegation.getId(),
                delegation.getPublicId(),
                delegation.getOwner().getId(),
                delegation.getDelegate().getId(),
                delegation.getStatus(),
                actorId));
    }

    private AuthException delegationExists() {

        return new AuthException(
                409,
                "DELEGATION_EXISTS",
                "이미 대기 중이거나 연결된 대리인이 있습니다.");
    }

    private boolean isActiveOwnerViolation(Throwable exception) {

        Throwable cause = exception;

        while (cause != null) {
            if (cause instanceof ConstraintViolationException violation) {
                String name = violation.getConstraintName();

                if (name != null && name.contains("uk_delegations_active_owner")) {
                    return true;
                }
            }

            cause = cause.getCause();
        }

        return false;
    }
}
