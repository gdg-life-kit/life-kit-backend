package com.lifekit.backend.preview.service;

import static com.lifekit.backend.preview.service.PreviewException.Code.*;

import com.lifekit.backend.preview.dto.PreviewResponse;
import com.lifekit.backend.preview.dto.PreviewResponse.Status;
import com.lifekit.backend.preview.repository.TaskPreviewRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TaskPreviewService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final TaskPreviewRepository repository;
    private final ObjectProvider<Clock> clocks;

    // #29에서 PREVIEW 권한 검증을 마친 토큰의 내부 ID만 전달받는다.
    @Transactional
    public PreviewResponse preview(long verifiedTokenId) {
        if (verifiedTokenId <= 0) {
            throw new PreviewException(INVALID_LINK);
        }
        var task = repository.lockByToken(verifiedTokenId)
                .orElseThrow(() -> new PreviewException(ACCESS_ENDED));

        // 잠금 대기 중 기한이 지날 수 있다. 두 UTC 경계 모두 정각부터 차단한다.
        var now = LocalDateTime.ofInstant(clocks.getIfAvailable(Clock::systemUTC).instant(), ZoneOffset.UTC);
        var deadline = task.shareUntil().isBefore(task.tokenExpiresAt()) ? task.shareUntil() : task.tokenExpiresAt();
        if (!now.isBefore(deadline)
                || "EXPIRED".equals(task.status()) || "REVOKED".equals(task.status())) {
            throw new PreviewException(ACCESS_ENDED);
        }

        Status status;
        try {
            status = Status.valueOf(task.status());
        } catch (IllegalArgumentException e) {
            throw new PreviewException(REQUEST_FORBIDDEN);
        }

        // DB 컬럼이 명세보다 길어도 소유자 이름이나 업무명을 임의로 잘라 반환하지 않는다.
        if (!task.requestId().matches("[A-Za-z0-9_-]{1,64}")
                || invalidText(task.ownerName(), 30) || invalidText(task.title(), 50)) {
            throw new PreviewException(INTERNAL_ERROR);
        }
        var expiresAt = deadline.atOffset(ZoneOffset.UTC).atZoneSameInstant(SEOUL).toOffsetDateTime();
        return new PreviewResponse(task.requestId(), task.ownerName(), task.title(), status, expiresAt);
    }

    private boolean invalidText(String value, int limit) {
        return value.isBlank() || value.codePointCount(0, value.length()) > limit;
    }
}
