package com.lifekit.backend.auth.kakao.service;

import com.lifekit.backend.auth.kakao.entity.KakaoAuthFlow;
import com.lifekit.backend.auth.kakao.repository.KakaoAuthFlowRepository;
import com.lifekit.backend.auth.service.AuthException;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KakaoAuthFlowService {

    private static final long FLOW_EXPIRATION_MINUTES = 5;

    private final KakaoAuthFlowRepository repository;
    private final KakaoClient kakaoClient;

    public KakaoAuthFlowService(
            KakaoAuthFlowRepository repository,
            KakaoClient kakaoClient) {

        this.repository = repository;
        this.kakaoClient = kakaoClient;
    }

    @Transactional
    public StartedFlow start() {
        String cookieToken = KakaoTokenUtil.randomToken();
        String state = KakaoTokenUtil.randomToken();

        String authorizationUrl = kakaoClient.authorizationUrl(state);

        LocalDateTime now = KakaoTokenUtil.now();

        KakaoAuthFlow flow = new KakaoAuthFlow(
                KakaoTokenUtil.hash(cookieToken),
                KakaoTokenUtil.hash(state),
                now,
                now.plusMinutes(FLOW_EXPIRATION_MINUTES));

        repository.saveAndFlush(flow);

        return new StartedFlow(authorizationUrl, cookieToken);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void consume(String cookieToken, String state) {
        if (!KakaoTokenUtil.isValidToken(cookieToken)
                || !KakaoTokenUtil.isValidToken(state)) {

            throw invalidFlow();
        }

        KakaoAuthFlow flow = repository
                .findByCookieHash(KakaoTokenUtil.hash(cookieToken))
                .orElseThrow(this::invalidFlow);

        LocalDateTime now = KakaoTokenUtil.now();

        if (!flow.isAvailable(now)
                || !KakaoTokenUtil.matches(
                flow.getStateHash(),
                KakaoTokenUtil.hash(state))) {

            throw invalidFlow();
        }

        flow.consume(now);
        repository.saveAndFlush(flow);
    }

    private AuthException invalidFlow() {
        return new AuthException(
                400,
                "KAKAO_INVALID_FLOW",
                "유효하지 않은 카카오 인증 요청입니다.");
    }

    public record StartedFlow(
            String authorizationUrl,
            String cookieToken) {}
}
