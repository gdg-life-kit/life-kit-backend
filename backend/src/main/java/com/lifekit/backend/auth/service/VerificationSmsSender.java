package com.lifekit.backend.auth.service;

public interface VerificationSmsSender {

    interface Live extends VerificationSmsSender {}

    void sendCode(String phone, String code);
}
