package com.lifekit.backend.work.service;

@FunctionalInterface
public interface WorkTokenResolver {

    // #29에서 현재 요청의 TaskLinkCredential을 대조해 토큰 내부 ID만 식별한다.
    // #44가 거부 이력도 기록하도록 업무 잠금과 만료·회수 판정은 열람 트랜잭션에 맡긴다.
    long resolveTokenId();
}
