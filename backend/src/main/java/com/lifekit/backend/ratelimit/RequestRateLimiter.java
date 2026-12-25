package com.lifekit.backend.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;
import org.springframework.web.servlet.HandlerMapping;

@Component
@RequestScope
@RequiredArgsConstructor
public class RequestRateLimiter {

    private static final String GUEST = "/api/v1/guest/request";
    private final RateLimitService limits;
    private final ClientAddressResolver addresses;
    private final HttpServletRequest request;

    private RateLimitType checkedType;
    private long checkedId;
    private RateLimitExceededException denial;

    RateLimitExceededException denial() {
        return denial;
    }

    // #64에서 인증된 대리인 ID를 사용한다. 연결 ID와 멱등성 키를 바꿔도 한 회원의 한도를 공유한다.
    public void checkHandoverStart(long memberId) {
        checkOnce(RateLimitType.HAND_02, memberId, () -> limits.checkHandoverStart(memberId));
    }

    // #29의 유효성 확인 후 #40의 기존 결과 조회 전에 호출한다. LINK-04 신규 기록 권한은 별도 검사한다.
    public void checkTaskLink(long tokenId) {
        RateLimitType type = linkType(true);
        if (type != null) {
            checkOnce(type, tokenId, () -> limits.checkTaskLink(type, tokenId));
        }
    }

    // 헤더 파싱 또는 토큰 조회에서 INVALID_LINK로 판정된 경우에만 호출한다.
    // 만료·회수(410)와 업무 권한 오류(403)는 같은 IP의 비정상 요청으로 집계하지 않는다.
    public void checkInvalidLink() {
        if (linkType(true) != null) {
            checkOnce(RateLimitType.INVALID_LINK, 0, () -> limits.checkInvalidLink(addresses.resolve(request)));
        }
    }

    // 전역 응답 처리에서는 다른 API의 401과 매핑이 없는 요청을 그대로 통과시킨다.
    boolean isLimitedLinkRequest() {
        return linkType(false) != null;
    }

    private RateLimitType linkType(boolean requireLinkMapping) {
        // 실제 MVC 매핑으로 판별해 쿼리와 컨텍스트 경로에 따라 집계 기준이 바뀌지 않도록 한다.
        var pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return switch (request.getMethod() + " " + pattern) {
            case "GET " + GUEST, "HEAD " + GUEST -> RateLimitType.LINK_01;
            case "POST " + GUEST + "/decision" -> RateLimitType.LINK_02;
            case "POST " + GUEST + "/records" -> RateLimitType.LINK_04;
            case "GET " + GUEST + "/work", "HEAD " + GUEST + "/work" -> null; // LINK-03에는 429 응답이 없다.
            default -> {
                if (requireLinkMapping) {
                    throw new IllegalStateException("문자 링크 API 매핑을 확인해 주세요.");
                }
                yield null;
            }
        };
    }

    // 한 HTTP 요청에서 여러 계층이 검사해도 한 번만 차감한다. 재시도는 새 요청이므로 다시 집계된다.
    private synchronized void checkOnce(RateLimitType type, long id, Runnable check) {
        if (denial != null) {
            throw denial;
        }
        if (checkedType != null) {
            if (checkedType != type || checkedId != id) {
                throw new IllegalStateException("한 요청에서 제한 대상이 변경되었습니다.");
            }
            return;
        }
        try {
            check.run();
            checkedType = type;
            checkedId = id;
        } catch (RateLimitExceededException exception) {
            denial = exception;
            throw exception;
        }
    }
}
