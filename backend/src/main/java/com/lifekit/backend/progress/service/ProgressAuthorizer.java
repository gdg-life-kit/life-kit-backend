package com.lifekit.backend.progress.service;

@FunctionalInterface
public interface ProgressAuthorizer {

    // #29에서 현재 요청의 문자 링크로 PREVIEW 권한을 검증하고 토큰 내부 ID를 반환한다.
    // 완료 후 동일 키 재시도를 허용하기 위해 신규 기록 가능 여부는 멱등성 검사 후 판단한다.
    long authorizeProgress();
}
