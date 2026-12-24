package com.lifekit.backend.handover.end.service;

import com.lifekit.backend.auth.service.AuthException;
import com.lifekit.backend.delegation.entity.DelegationStatus;
import com.lifekit.backend.delegation.event.DelegationChangedEvent;
import com.lifekit.backend.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class DelegationRevocationListener {

    private final HandoverEndService end;
    private final UserRepository users;
    private final EntityManager entityManager;

    // #26이 연결 행을 잠근 트랜잭션 안에서 처리한다. 회수나 발송 중단 실패 시 해제도 롤백한다.
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void onChange(DelegationChangedEvent event) {
        if (event.status() != DelegationStatus.REVOKED) {
            return;
        }
        // 이벤트의 두 당사자 중 실제 요청자는 DEL-04에서 인증된 JWT로 식별한다.
        long actor = EndMember.requireId(SecurityContextHolder.getContext().getAuthentication(), users);
        if (actor != event.ownerId() && actor != event.delegateId()) {
            throw new AuthException(403, "FORBIDDEN", "허용되지 않은 작업입니다.");
        }
        try {
            end.endOnRevocation(actor, event.ownerId(), event.delegateId(), event.delegationId());
            // 커밋까지 지연되는 문자 갱신도 여기서 확인해 내부 장애를 DEL-04의 500으로 전달한다.
            entityManager.flush();
        } catch (RuntimeException failure) {
            throw new AuthException(500, "INTERNAL_ERROR", "인계 종료 처리에 실패했습니다.");
        }
    }
}
