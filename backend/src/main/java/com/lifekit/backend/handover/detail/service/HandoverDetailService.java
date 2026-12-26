package com.lifekit.backend.handover.detail.service;

import static com.lifekit.backend.handover.detail.service.HandoverDetailException.Code.*;

import com.lifekit.backend.handover.detail.dto.HandoverDetailResponse;
import com.lifekit.backend.handover.detail.dto.HandoverDetailResponse.Status;
import com.lifekit.backend.handover.detail.repository.HandoverDetailRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class HandoverDetailService {

    private final HandoverDetailRepository repository;

    // 첫 조회 시점의 권한, 업무, 문자, 기록을 같은 스냅샷에서 읽는다. 다음 요청에서는 새로 검증한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public HandoverDetailResponse detail(long authenticatedMemberId, String handoverId) {
        if (authenticatedMemberId <= 0) {
            throw new HandoverDetailException(AUTH_REQUIRED);
        }
        if (!HandoverDetailResponse.validId(handoverId)) {
            throw new HandoverDetailException(INVALID_INPUT);
        }
        try {
            var header = repository.findHeader(handoverId, authenticatedMemberId)
                    .orElseThrow(() -> new HandoverDetailException(NOT_FOUND));
            if (!header.allowed()) {
                throw new HandoverDetailException(FORBIDDEN);
            }
            return new HandoverDetailResponse(handoverId, header.ownerName(), Status.valueOf(header.status()),
                    header.startedAt(), repository.findRequests(header.id()));
        } catch (DataAccessException | IllegalArgumentException e) {
            // 필수 데이터 누락 또는 명세 위반 시 이름, 메모, SQL 등을 외부 오류에 담지 않는다.
            throw new HandoverDetailException(INTERNAL_ERROR);
        }
    }
}
