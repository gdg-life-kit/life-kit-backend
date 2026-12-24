package com.lifekit.backend.auth.service;

public interface VerificationSmsSender {

    void sendCode(String phone, String code);
}
