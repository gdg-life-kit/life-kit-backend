package com.lifekit.backend.auth.kakao.service;

import com.lifekit.backend.auth.kakao.dto.KakaoExchangeRequest;
import com.lifekit.backend.auth.kakao.service.KakaoMemberService.ExchangeResult;
import org.springframework.stereotype.Service;

@Service
public class KakaoExchangeService {

    private final KakaoAuthFlowService flowService;
    private final KakaoClient kakaoClient;
    private final KakaoMemberService memberService;

    public KakaoExchangeService(
            KakaoAuthFlowService flowService,
            KakaoClient kakaoClient,
            KakaoMemberService memberService) {

        this.flowService = flowService;
        this.kakaoClient = kakaoClient;
        this.memberService = memberService;
    }

    public ExchangeResult exchange(
            String cookieToken,
            KakaoExchangeRequest request) {

        flowService.consume(cookieToken, request.state());

        Long kakaoUserId =
                kakaoClient.exchangeUserId(request.code());

        return memberService.findOrPrepare(kakaoUserId);
    }
}
