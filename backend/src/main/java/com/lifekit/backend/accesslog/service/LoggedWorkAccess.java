package com.lifekit.backend.accesslog.service;

import com.lifekit.backend.work.service.WorkAccess;
import com.lifekit.backend.work.service.WorkException;
import java.util.function.LongFunction;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Fallback;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Fallback // #54의 단독 테스트에서 등록하는 열람 대역을 우선한다.
public class LoggedWorkAccess implements WorkAccess {

    private final AccessLogService logs;

    @Override
    public <T> T readSharedInfo(long tokenId, LongFunction<T> reader) {
        try {
            // #29가 식별한 토큰으로 #44가 잠근 업무만 #54에 전달한다.
            return logs.readSharedInfo(tokenId, taskId -> {
                try {
                    return reader.apply(taskId);
                } catch (WorkException denied) {
                    // 조회 도중의 거부도 실패 이력을 커밋한 뒤 원래 오류 코드로 응답한다.
                    throw new AccessLogException(switch (denied.getCode()) {
                        case INVALID_LINK -> AccessLogException.Code.INVALID_LINK;
                        case REQUEST_FORBIDDEN -> AccessLogException.Code.REQUEST_FORBIDDEN;
                        case ACCESS_ENDED -> AccessLogException.Code.ACCESS_ENDED;
                        case INTERNAL_ERROR -> AccessLogException.Code.INTERNAL_ERROR;
                    });
                }
            });
        } catch (AccessLogException failure) {
            throw new WorkException(switch (failure.getCode()) {
                case INVALID_LINK -> WorkException.Code.INVALID_LINK;
                case REQUEST_FORBIDDEN -> WorkException.Code.REQUEST_FORBIDDEN;
                case ACCESS_ENDED -> WorkException.Code.ACCESS_ENDED;
                case INTERNAL_ERROR -> WorkException.Code.INTERNAL_ERROR;
            });
        }
    }
}
