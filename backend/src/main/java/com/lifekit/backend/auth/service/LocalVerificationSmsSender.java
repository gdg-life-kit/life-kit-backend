package com.lifekit.backend.auth.service;

import org.springframework.stereotype.Component;

@Component
public class LocalVerificationSmsSender
        implements VerificationSmsSender {

    @Override
    public void sendCode(String phone, String code) {
        // 로컬 대체 발송기: 인증번호를 출력하거나 실제 SMS를 발송하지 않는다.
    }
}
