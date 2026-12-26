package com.lifekit.backend.progress.service;

import static com.lifekit.backend.progress.service.ProgressException.Code.INVALID_LINK;

import com.lifekit.backend.progress.dto.ProgressRequest;
import com.lifekit.backend.progress.dto.WorkResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ProgressRequestService {

    private final ObjectProvider<ProgressAuthorizer> authorizers;
    private final ObjectProvider<ProgressRateLimiter> limits;
    private final TaskProgressService progress;

    // #29의 권한 검증과 업무 기록 저장이 같은 트랜잭션에 참여한다.
    @Transactional
    public WorkResponse write(String key, ProgressRequest request) {
        if (request == null || key == null) {
            throw new ProgressException(ProgressException.Code.INVALID_INPUT);
        }
        // 선행 연동이 없을 때 인증이나 요청 제한을 생략하지 않는다.
        var limiter = limits.getObject();
        long tokenId;
        try {
            tokenId = authorizers.getObject().authorizeProgress();
            if (tokenId <= 0) {
                throw new ProgressException(INVALID_LINK);
            }
        } catch (ProgressException e) {
            // 만료·회수 및 권한 부족은 잘못된 링크로 집계하지 않는다.
            if (e.getCode() == INVALID_LINK) {
                limiter.checkInvalidLink();
            }
            throw e;
        }
        limiter.checkTaskLink(tokenId);
        return progress.write(tokenId, key, request);
    }
}
