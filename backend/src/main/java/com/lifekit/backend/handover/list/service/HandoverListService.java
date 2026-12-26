package com.lifekit.backend.handover.list.service;

import static com.lifekit.backend.handover.list.service.HandoverListException.Code.*;

import com.lifekit.backend.handover.list.dto.HandoverListResponse;
import com.lifekit.backend.handover.list.repository.HandoverListRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class HandoverListService {

    private final HandoverListRepository repository;

    // #14 인증 주체에서 얻은 회원 ID만 사용한다. 한 회원의 역할은 인계마다 다를 수 있다.
    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public HandoverListResponse list(long authenticatedMemberId) {
        if (authenticatedMemberId <= 0) {
            throw new HandoverListException(AUTH_REQUIRED);
        }
        try {
            return new HandoverListResponse(repository.findVisibleTo(authenticatedMemberId));
        } catch (DataAccessException | IllegalArgumentException e) {
            // 저장된 개인정보나 SQL이 외부 오류 메시지에 포함되지 않도록 한다.
            throw new HandoverListException(INTERNAL_ERROR);
        }
    }
}
