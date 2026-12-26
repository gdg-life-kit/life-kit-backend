package com.lifekit.backend.preview.service;

import static com.lifekit.backend.preview.service.PreviewException.Code.INVALID_LINK;

import com.lifekit.backend.preview.dto.PreviewResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PreviewRequestService {

    private final ObjectProvider<PreviewAuthorizer> authorizers;
    private final ObjectProvider<PreviewRateLimiter> limits;
    private final TaskPreviewService previews;

    // #29의 권한 검증과 업무 재조회가 같은 트랜잭션에 참여한다.
    @Transactional
    public PreviewResponse preview() {
        // 선행 연동이 없을 때 인증이나 요청 제한을 생략하지 않는다.
        var limiter = limits.getObject();
        long tokenId;
        try {
            tokenId = authorizers.getObject().authorizePreview();
            if (tokenId <= 0) {
                throw new PreviewException(INVALID_LINK);
            }
        } catch (PreviewException e) {
            // 만료·회수 및 권한 부족은 잘못된 링크로 집계하지 않는다.
            if (e.getCode() == INVALID_LINK) {
                limiter.checkInvalidLink();
            }
            throw e;
        }
        limiter.checkTaskLink(tokenId);
        return previews.preview(tokenId);
    }
}
