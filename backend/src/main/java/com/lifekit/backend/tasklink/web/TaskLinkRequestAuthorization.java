package com.lifekit.backend.tasklink.web;

import com.lifekit.backend.decision.dto.Decision;
import com.lifekit.backend.decision.service.DecisionAuthorizer;
import com.lifekit.backend.preview.service.PreviewAuthorizer;
import com.lifekit.backend.progress.service.ProgressAuthorizer;
import com.lifekit.backend.tasklink.service.TaskAccessTokenService;
import com.lifekit.backend.tasklink.service.TaskLinkAction;
import com.lifekit.backend.tasklink.service.TaskLinkCredential;
import com.lifekit.backend.work.service.WorkTokenResolver;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class TaskLinkRequestAuthorization implements PreviewAuthorizer, WorkTokenResolver,
        DecisionAuthorizer, ProgressAuthorizer {

    private final HttpServletRequest request;
    private final TaskAccessTokenService tokens;

    @Override
    public long authorizePreview() {
        // #52의 조회 트랜잭션이 끝날 때까지 토큰과 업무의 공유 잠금을 유지한다.
        return tokens.authorizeRequest(credential(), TaskLinkAction.PREVIEW).access().tokenId();
    }

    @Override
    public long resolveTokenId() {
        // #54는 식별만 수행한다. 열람 허가는 #44의 별도 기록 트랜잭션에서 판정한다.
        return tokens.identifyForAccessLog(credential());
    }

    @Override
    public long authorizeDecision(Decision decision) {
        // 동일 결정에도 토큰 ID만 반환한다. 최초 응답과 알림 여부는 #48이 잠금 후 판정한다.
        var action = switch (decision) {
            case ACCEPT -> TaskLinkAction.ACCEPT;
            case REJECT -> TaskLinkAction.REJECT;
        };
        return tokens.precheckWrite(credential(), action);
    }

    @Override
    public long authorizeProgress() {
        // 완료된 업무도 같은 키의 재시도는 가능하다. #50이 신규 저장에만 완료 제한을 적용한다.
        return tokens.precheckWrite(credential(), TaskLinkAction.PREVIEW);
    }

    private TaskLinkCredential credential() {
        // 인터셉터가 남긴 현재 요청의 자격 정보만 사용하며 누락 시 서비스가 INVALID_LINK로 거부한다.
        Object value = request.getAttribute(TaskLinkWebConfig.CREDENTIAL);
        return value instanceof TaskLinkCredential credential ? credential : null;
    }
}
